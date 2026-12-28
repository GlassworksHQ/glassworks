/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.setup.LanSetup
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.QuietMotion

/**
 * The Manage page's code on the panel's screen (#33): what it's for, the six digits, and Close. Drawn
 * by the service over everything (an overlay window, which the app may draw: SYSTEM_ALERT_WINDOW), so
 * it shows whatever the activity is doing. Main thread. Without touch ([touch] false, `Input.NONE`) there
 * is no Close: the code goes when it is used or runs out (#34).
 */
class CodeOverlay(private val context: Context, private val touch: Boolean, private val onClose: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: FrameLayout? = null

    fun show(shown: PanelCode.Shown?) {
        view?.let { wm.takeDown(it, softly = shown == null, privateContent = true) }
        view = null
        if (shown == null) return
        if (!Settings.canDrawOverlays(context)) {
            Log.w(TAG, "can't show the Manage code: the app may not draw over other apps")
            return
        }
        lateinit var v: FrameLayout
        v = build(context, shown, { if (view === v) onClose() }, touch)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { OverlayWindow.add(wm, v, lp) }.onSuccess {
            view = v
            if (Motion.animatorsOn(context)) {
                val dim = v.getChildAt(0)
                dim.alpha = 0f
                dim.animate().alpha(1f).setDuration(260).start()
            }
            QuietMotion(v, { true }, { touch }).enter(v.getChildAt(1))
            RemoteBanner.aboveCode()
        }.onFailure { Log.w(TAG, "can't show the Manage code", it) }
    }

    companion object {
        /** The Manage page's log tag, which this overlay belongs to. */
        private const val TAG = AppManage.TAG

        /** Keep the two sentences together when each fits. Otherwise let Android balance the lines. */
        internal fun instructions(words: String, paint: android.graphics.Paint, room: Int): String {
            val end = words.indexOfAny(charArrayOf('.', '。')) + 1
            if (end == 0) return words
            val first = words.substring(0, end)
            val second = words.substring(end).trimStart()
            return if (second.isNotEmpty() && paint.measureText(first) <= room && paint.measureText(second) <= room)
                "$first\n$second" else words
        }

        /** The overlay's view, also for the mock-ups. */
        fun build(context: Context, shown: PanelCode.Shown, onClose: () -> Unit, touch: Boolean = true): FrameLayout {
            val setup = shown.purpose == LanSetup.PURPOSE
            val look = if (setup) OverlayLook(Themes.DEFAULT.palette) else OverlayLook.now(context)
            val g = Glass(context, look.colors)
            val dp = g.dp
            val config = context.resources.configuration
            val narrow = config.screenWidthDp < 540
            val compact = config.screenHeightDp < 420 || config.screenHeightDp < 540 && config.fontScale > 1.15f
            fun px(v: Int) = (v * dp).toInt()
            fun row(gap: Int) = LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(gap) }
            val codeSp = if (compact) 48f else if (narrow) 66f else 76f
            val margin = px(if (compact) 8 else 16)
            val cardWidth = minOf(px(494), context.resources.displayMetrics.widthPixels - margin * 2)
            val side = px(if (narrow) 22 else 30)
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(side, px(if (compact) 14 else if (narrow) 30 else 36), side, px(if (compact) 12 else 26))
                addView(g.text(14f, look.glassMu, 550).apply {
                    text = if (setup) manageText("manage.code.setup") else manageText("manage.code.manage")
                    letterSpacing = .115f
                    gravity = Gravity.CENTER
                }, row(0))
                addView(g.text(if (narrow || compact) 26f else 28f, look.glassInk, 530).apply {
                    text = shown.label.removeSuffix(".")
                    letterSpacing = -.02f
                    gravity = Gravity.CENTER
                    breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                }, row(if (compact) 6 else 12))
                addView(object : TextView(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                            // Sized on a copy of the paint: a size set only when it changes asks for no second layout.
                            val p = android.text.TextPaint(paint).apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, codeSp, resources.displayMetrics) }
                            while (p.measureText(text.toString()) > room && p.textSize > 24 * dp) p.textSize *= 0.94f
                            if (p.textSize != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, p.textSize)
                        }
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }.apply {
                    text = shown.code.chunked(3).joinToString("  ")
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, codeSp)
                    typeface = Inter.typeface(context, Inter.LIGHT, codeSp)
                    setTextColor(look.glassInk)
                    includeFontPadding = false
                    fontFeatureSettings = "tnum"
                    gravity = Gravity.CENTER
                    letterSpacing = .045f
                    maxLines = 1
                }, row(if (compact) 6 else 16))
                addView(g.text(17f, look.glassMu).apply {
                    gravity = Gravity.CENTER
                    maxWidth = px(400)
                    text = instructions(manageText("manage.code.instructions"), paint, minOf(maxWidth, cardWidth - 2 * side))
                    setLineSpacing(0f, 1.2f)
                    breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                }, row(if (compact) 6 else 16))
                if (touch) addView(g.ghost(manageText("manage.code.close")).apply {
                    minHeight = px(48)
                    setPadding(px(26), px(8), px(26), px(8))
                    setOnClickListener { onClose() }
                }, row(if (compact) 12 else 24))
            }
            // The service wakes the dashboard and takes down the idle clock before adding this window.
            // Consume even a DOWN outside the card, without making the veil a TalkBack action.
            return object : FrameLayout(context) {
                override fun onTouchEvent(event: android.view.MotionEvent) = true
            }.apply {
                // Fade the tint independently so dismissal can hide the digits at once.
                addView(object : View(context) {
                    override fun hasOverlappingRendering() = false
                }.apply {
                    setBackgroundColor(OverlayLook.withAlpha(look.palette.ground, if (look.light) .40f else .35f))
                }, FrameLayout.LayoutParams(-1, -1))
                // Only unusually short screens or large type need to scroll.
                addView(ScrollView(context).apply {
                    background = GlassPill.quiet(look, 30 * dp)
                    clipToOutline = true
                    addView(col, FrameLayout.LayoutParams(-1, -2))
                }, FrameLayout.LayoutParams(cardWidth, -2, Gravity.CENTER).apply {
                    setMargins(margin, margin, margin, margin)
                })
            }
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.platform.PanelAddress
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.StackView

/**
 * "Which panel is this?" from the Manage page: the panel's name across its own screen for a few seconds, over whatever it
 * shows, with the Glassworks mark breathing so it catches the eye from across a room. A tap closes it. A screen that was
 * dark goes dark again after. [show] any thread, the rest main.
 */
class IdentifyOverlay(
    private val context: Context, private val screen: ScreenPolicy,
    /** A browser controls or watches the panel ([RemoteBanner]): nothing of this covers the line that says so. */
    private val saysWho: () -> Boolean = { false },
    /** It controls it, and so has the screen on: this doesn't turn it off again. */
    private val inControl: () -> Boolean = { false },
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var wasAsked = false
    private val end = Runnable { hide() }

    fun show(name: String): String? {
        if (!Settings.canDrawOverlays(context)) return manageText("manage.identify.blocked")
        main.post { up(name) }
        return null
    }

    private fun up(name: String) {
        if (saysWho()) return
        val again = view != null
        remove()
        // Turned off by someone, not by idling: back to that once the name is gone.
        if (!again) wasAsked = !screen.screenOn && screen.offByRequest
        val v = build(context, name, PanelAddress.now(context).orEmpty()) { hide() }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE,
        )
        screen.stayReadable(REASON, true, keepOn = false)
        screen.wake(REASON)
        runCatching { wm.addView(v, lp) }.onFailure {
            Log.w(AppManage.TAG, "can't show which panel this is", it)
            finish()
            return
        }
        view = v
        main.removeCallbacks(end)
        main.postDelayed(end, PanelScreen.IDENTIFY_MS)
    }

    /** The name goes; also when the service stops. */
    fun hide() {
        main.removeCallbacks(end)
        if (view == null) return
        remove()
        finish()
    }

    private fun finish() {
        screen.stayReadable(REASON, false)
        if (wasAsked && !inControl()) screen.sleep(REASON)
        wasAsked = false
    }

    private fun remove() {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    companion object {
        private const val REASON = "identify"

        /** The overlay's view, also for the mock-ups. */
        fun build(context: Context, name: String, address: String, onClose: () -> Unit): View {
            val dp = context.resources.displayMetrics.density
            fun text(s: String, sp: Float, weight: Int, color: Int) = TextView(context).apply {
                text = s
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                typeface = Inter.typeface(context, weight, sp)
                setTextColor(color)
                gravity = Gravity.CENTER
            }
            val mark = StackView(context).apply {
                looks = listOf(StackView.Look.LIT, StackView.Look.OUTLINE, StackView.Look.OUTLINE)
                if (Motion.animatorsOn(context)) addOnAttachStateChangeListener(Breathe(this))
            }
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val side = (132 * dp).toInt()
                addView(mark, LinearLayout.LayoutParams(side, side).apply { bottomMargin = (26 * dp).toInt() })
                addView(text(name, 48f, Inter.LIGHT, FG).apply { maxLines = 3 }, LinearLayout.LayoutParams(-2, -2))
                addView(text(address, 17f, Inter.REGULAR, MUTED).apply { setPadding(0, (14 * dp).toInt(), 0, 0) }, LinearLayout.LayoutParams(-2, -2))
            }
            return FrameLayout(context).apply {
                setBackgroundColor(GROUND)
                addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { leftMargin = (24 * dp).toInt(); rightMargin = (24 * dp).toInt() })
                contentDescription = name
                isClickable = true
                setOnClickListener { onClose() }
            }
        }

        /** The mark's light, up and down while it's on screen. */
        private class Breathe(private val mark: StackView) : View.OnAttachStateChangeListener {
            private val light = ObjectAnimator.ofFloat(mark, "glow", 0.55f, 1f).apply {
                duration = 900
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
            }
            override fun onViewAttachedToWindow(v: View) = light.start()
            override fun onViewDetachedFromWindow(v: View) = light.cancel()
        }

        private val GROUND = 0xFF0A0B0F.toInt()
        private val FG = 0xFFF4F4F5.toInt()
        private val MUTED = 0xFFA1A1AA.toInt()
    }
}

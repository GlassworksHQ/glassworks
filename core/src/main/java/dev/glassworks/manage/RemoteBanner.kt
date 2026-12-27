/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.ui.Inter

/**
 * "Alex is controlling this panel", at the top of the panel's screen for as long as a browser does ([ManageRemote]), with
 * Stop where the screen takes a tap. A window of its own over everything, so a remote touch can't reach it and no picture
 * holds it. It keeps the screen on. [show] any thread, the rest main.
 */
class RemoteBanner(
    private val context: Context, private val touch: Boolean, private val screen: ScreenPolicy,
    /** Runs before the banner goes up: what would cover it goes. */
    private val before: () -> Unit = {},
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null

    /** [who]'s banner, or none for null; null, or why it can't show. [watches]: they only look, so the screen stays as it is, dark or on. */
    fun show(who: String?, watches: Boolean, stop: () -> Unit): String? {
        if (who != null && !Settings.canDrawOverlays(context)) return manageText("manage.remote.noBanner")
        main.post { put(who, watches, stop) }
        return null
    }

    private fun put(who: String?, watches: Boolean, stop: () -> Unit) {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
        screen.stayReadable(REASON, who != null, keepOn = !watches)
        if (who == null) return
        before()
        if (!watches) screen.wake(REASON)
        val v = build(context, who, if (touch) stop else null, watches)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        runCatching { wm.addView(v, lp) }.onSuccess { view = v }.onFailure {
            // Nobody at the panel would know: it ends.
            Log.w(AppManage.TAG, "can't show that a browser controls the panel, so it stops", it)
            screen.stayReadable(REASON, false)
            stop()
        }
    }

    companion object {
        private const val REASON = "remote_control"

        /** The banner, also for the mock-ups; [stop] null: the screen takes no tap, so there's no button. */
        fun build(context: Context, who: String, stop: (() -> Unit)?, watches: Boolean = false): View {
            val dp = context.resources.displayMetrics.density
            fun px(v: Int) = (v * dp).toInt()
            fun text(s: String, weight: Int) = TextView(context).apply {
                text = s
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Inter.typeface(context, weight, 15f)
                setTextColor(FG)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val pill = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { cornerRadius = 999 * dp; setColor(GROUND); setStroke(px(1), LINE) }
                setPadding(px(16), px(6), px(if (stop == null) 16 else 6), px(6))
                addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(LIVE) } },
                    LinearLayout.LayoutParams(px(9), px(9)).apply { rightMargin = px(10) })
                addView(text(if (watches) manageText("manage.remote.watching", "name" to who) else manageText("manage.remote.banner", "name" to who), Inter.REGULAR).apply { setPadding(0, px(8), 0, px(8)); maxWidth = context.resources.displayMetrics.widthPixels - px(if (stop == null) 90 else 200) }, LinearLayout.LayoutParams(-2, -2))
                if (stop != null) addView(text(manageText("manage.remote.stop"), Inter.MEDIUM).apply {
                    background = GradientDrawable().apply { cornerRadius = 999 * dp; setColor(BUTTON) }
                    gravity = Gravity.CENTER
                    minHeight = px(40)
                    setPadding(px(18), px(8), px(18), px(8))
                    isClickable = true
                    setOnClickListener { stop() }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = px(14) })
            }
            // Room around it as padding: a margin on a centered child of a window its own size cuts its far edge off.
            return FrameLayout(context).apply {
                setPadding(px(16), px(10), px(16), px(10))
                addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
        }

        private val GROUND = 0xF2101218.toInt()
        private val LINE = 0x33FFFFFF
        private val BUTTON = 0x26FFFFFF
        private val FG = 0xFFF4F4F5.toInt()
        private val LIVE = 0xFFFB7185.toInt()
    }
}

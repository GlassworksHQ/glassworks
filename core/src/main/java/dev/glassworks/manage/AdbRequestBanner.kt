/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

/**
 * Quiet top-of-screen banner shown after Glassworks covers Android's "Allow USB debugging?" dialog,
 * telling anyone at the panel to approve the request under Manage → Security. Dismissible on touch
 * screens (without approving or denying the pending connection) and automatically cleared once the
 * request is answered or times out. [show] may be called from any thread.
 */
class AdbRequestBanner(
    private val context: Context,
    private val touch: Boolean,
    private val autoHideMs: Long = AUTO_HIDE_MS,
) {
    private val wm: WindowManager? by lazy { context.getSystemService(WindowManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private var view: FrameLayout? = null
    private val autoHide = Runnable { put(null) }

    /** Shows the banner for [key], or hides any current banner when [key] is null. */
    fun show(key: AdbKey?) {
        if (key != null && !Settings.canDrawOverlays(context)) return
        main.post { put(key) }
    }

    private fun put(key: AdbKey?) {
        main.removeCallbacks(autoHide)
        val manager = wm
        view?.let { v -> manager?.takeDown(v, softly = key == null && touch) }
        view = null
        if (key == null || manager == null) return
        if (!Settings.canDrawOverlays(context)) return
        lateinit var v: FrameLayout
        v = build(context, key.name, if (touch) ({ if (view === v) put(null) }) else null)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        runCatching { OverlayWindow.add(manager, v, lp) }.onSuccess {
            view = v
            v.post { if (view === v) v.announceForAccessibility(message(key.name)) }
            if (autoHideMs > 0L) main.postDelayed(autoHide, autoHideMs)
        }.onFailure {
            Log.w(AppManage.TAG, "can't show the USB debugging notice banner", it)
        }
    }

    companion object {
        /** How long the banner stays up if nobody dismisses or approves the request. */
        const val AUTO_HIDE_MS = 60_000L

        internal fun message(name: String?): String {
            val shown = name?.trim().orEmpty()
            return if (shown.isNotEmpty()) manageText("manage.usb.bannerNamed", "name" to shown)
            else manageText("manage.usb.banner")
        }

        /** The banner view, also used by mock-ups and contrast tests; [onDismiss] null omits the button (no-touch). */
        fun build(context: Context, name: String?, onDismiss: (() -> Unit)?): FrameLayout {
            val look = OverlayLook.now(context)
            val g = Glass(context, look.colors)
            fun px(v: Int) = (v * g.dp).toInt()
            val narrow = context.resources.configuration.screenWidthDp < 540
            val pill = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = GlassPill.quiet(look, 32 * g.dp)
                val vertical = px(if (onDismiss == null) 9 else 6)
                setPadding(px(20), vertical, px(if (onDismiss == null) 20 else 6), vertical)
                addView(
                    g.dot(if (look.light) 0xffb45309.toInt() else Glass.AMBER),
                    LinearLayout.LayoutParams(px(8), px(8)).apply { rightMargin = px(10) },
                )
                addView(
                    g.text(if (narrow) 15f else 16f, look.glassInk, Inter.MEDIUM).apply {
                        text = message(name)
                        setPadding(0, px(8), 0, px(8))
                        breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                    },
                    LinearLayout.LayoutParams(-2, -2, 1f),
                )
                if (onDismiss != null) addView(
                    g.ghost(manageText("manage.usb.bannerDismiss")).apply {
                        minHeight = px(44)
                        setPadding(px(20), px(8), px(20), px(8))
                        setOnClickListener { onDismiss() }
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { leftMargin = px(16) },
                )
            }
            return FrameLayout(context).apply {
                setPadding(px(16), px(12), px(16), px(12))
                addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
        }
    }
}

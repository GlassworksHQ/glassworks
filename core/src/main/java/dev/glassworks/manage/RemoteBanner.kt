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
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenReason
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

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
    private var view: FrameLayout? = null

    /** [who]'s banner, or none for null; null, or why it can't show. [watches]: they only look, so the screen stays as it is, dark or on. */
    fun show(who: String?, watches: Boolean, stop: () -> Unit): String? {
        if (who == null) raise = null // A code may already be ahead of put(null) in the main queue.
        if (who != null && !Settings.canDrawOverlays(context)) return manageText("manage.remote.noBanner")
        main.post { put(who, watches, stop) }
        return null
    }

    private fun put(who: String?, watches: Boolean, stop: () -> Unit) {
        if (view != null) raise = null
        view?.let { wm.takeDown(it, softly = who == null && touch) }
        view = null
        screen.stayReadable(ScreenReason.REMOTE_CONTROL, who != null, keepOn = !watches)
        if (who == null) return
        before()
        if (!watches) screen.wake(ScreenReason.REMOTE_CONTROL)
        attach(who, watches, stop)
    }

    private fun attach(who: String, watches: Boolean, stop: () -> Unit) {
        lateinit var v: FrameLayout
        v = build(context, who, if (touch) ({ if (view === v) stop() }) else null, watches)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        runCatching { OverlayWindow.add(wm, v, lp) }.onSuccess {
            val previous = view
            view = v
            raise = { attach(who, watches, stop) }
            if (previous == null) {
                v.post { if (view === v) v.announceForAccessibility(message(who, watches)) }
            } else wm.takeDown(previous, softly = false)
        }.onFailure {
            // Nobody at the panel would know: it ends.
            Log.w(AppManage.TAG, "can't show that a browser controls the panel, so it stops", it)
            screen.stayReadable(ScreenReason.REMOTE_CONTROL, false)
            stop()
        }
    }

    companion object {
        // The service owns one banner. If a code arrives during a session, Android puts the
        // newest overlay on top. Replace the banner above it before retiring the old window.
        @Volatile private var raise: (() -> Unit)? = null
        internal fun aboveCode() { raise?.invoke() }

        private fun message(who: String, watches: Boolean) =
            if (watches) manageText("manage.remote.watching", "name" to who)
            else manageText("manage.remote.banner", "name" to who)

        /** The banner, also for the mock-ups; [stop] null: the screen takes no tap, so there's no button. */
        fun build(context: Context, who: String, stop: (() -> Unit)?, watches: Boolean = false): FrameLayout {
            val look = OverlayLook.now(context)
            val g = Glass(context, look.colors)
            fun px(v: Int) = (v * g.dp).toInt()
            val narrow = context.resources.configuration.screenWidthDp < 540
            val pill = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = GlassPill.quiet(look, 32 * g.dp)
                val vertical = px(if (stop == null) 9 else 6)
                setPadding(px(20), vertical, px(if (stop == null) 20 else 6), vertical)
                addView(g.dot(if (look.light) 0xffc52149.toInt() else Glass.ROSE),
                    LinearLayout.LayoutParams(px(8), px(8)).apply { rightMargin = px(10) })
                // Give only the sentence a weight. Stop measures at its natural width even on a phone.
                addView(g.text(if (narrow) 16f else 17f, look.glassInk, Inter.MEDIUM).apply {
                    text = message(who, watches)
                    setPadding(0, px(8), 0, px(8))
                    breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                }, LinearLayout.LayoutParams(-2, -2, 1f))
                if (stop != null) addView(g.primary(manageText("manage.remote.stop")).apply {
                    minHeight = px(44)
                    setPadding(px(22), px(8), px(22), px(8))
                    setOnClickListener { stop() }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = px(18) })
            }
            // Room around it as padding: a margin on a centered child of a window its own size cuts its far edge off.
            return FrameLayout(context).apply {
                setPadding(px(16), px(12), px(16), px(12))
                addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import dev.glassworks.glassworks
import dev.glassworks.setup.SetupMessage
import dev.glassworks.ui.Glass

/**
 * Shown as an overlay window, [dev.glassworks.platform.OverlayWindow] (the app holds the SYSTEM_ALERT_WINDOW app-op on the
 * panel), so it also works while the activity is stopped or the kiosk isn't up yet. Without the
 * app-op it falls back to the current activity's decor view. Main thread only.
 */
@SuppressLint("ViewConstructor")
class ImprovOverlay(private val ctx: Context) {

    data class Model(
        val label: String,
        val title: String,
        val body: String,
        val primary: Pair<String, () -> Unit>? = null,
        val secondary: Pair<String, () -> Unit>? = null,
        val accent: Int = SKY,
        val busy: Boolean = false,
        /** The card's mark: Bluetooth for Improv over BLE, Wi-Fi when the Wi-Fi came another way (#460). */
        val mark: ImprovDone.Mark = ImprovDone.Mark.BLUETOOTH,
    )

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: Screen? = null
    private var attachedTo: ViewGroup? = null
    private var model: Model? = null

    /** Activity to attach to when overlays aren't allowed (set by ImprovController). */
    var fallbackActivity: (() -> Activity?)? = null

    val isShown: Boolean get() = root != null

    fun show(m: Model) {
        val opening = root == null
        if (opening && !attach()) return
        val screen = root ?: return
        val current = screen.page
        screen.icon.mark = m.mark
        val last = model
        model = m
        if (current.label.text != m.label) current.label.text = m.label
        // A countdown tick must leave the button under the finger and TalkBack focus in place.
        if (last != null && last.title == m.title && last.body == m.body && last.busy == m.busy &&
            last.accent == m.accent && last.primary?.first == m.primary?.first && last.secondary?.first == m.secondary?.first) return
        current.title.text = m.title
        current.body.text = m.body
        current.buttons.removeAllViews()
        m.secondary?.let { button ->
            current.action(button.first) { if (root === screen) model?.secondary?.second?.invoke() }
        }
        m.primary?.let { button ->
            current.action(button.first, primary = m.accent != GREEN) { if (root === screen) model?.primary?.second?.invoke() }
        }
        when {
            m.busy -> current.update(.8f, AMBER)
            m.accent == GREEN -> current.update(1f, GREEN)
            m.accent == ROSE -> current.update(.1f, ROSE)
            m.secondary == null -> current.update(.1f)
            else -> current.update(if (m.primary != null) .45f else .6f)
        }
        if (opening) current.enter()
    }

    fun flash() {
        root?.page?.identify()
    }

    fun hide() {
        val r = root ?: return
        root = null
        model = null
        val parent = attachedTo
        attachedTo = null
        r.page.leave { runCatching { if (parent != null) parent.removeView(r) else wm.removeView(r) } }
    }

    private fun attach(): Boolean {
        val r = Screen(ctx)
        if (Settings.canDrawOverlays(ctx)) {
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                dev.glassworks.platform.OverlayWindow.type(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE,
            ).apply { title = "${ctx.glassworks.build.product} Wi-Fi setup" }
            if (runCatching { dev.glassworks.platform.OverlayWindow.add(wm, r, lp) }.onFailure { Log.w(TAG, "overlay addView failed", it) }.isSuccess) {
                root = r
                return true
            }
        }
        val act = fallbackActivity?.invoke()
        val decor = act?.window?.decorView as? ViewGroup
        if (decor == null) {
            Log.w(TAG, "can't show the Improv overlay: no SYSTEM_ALERT_WINDOW and no resumed activity")
            return false
        }
        decor.addView(r, ViewGroup.LayoutParams(-1, -1))
        attachedTo = decor
        root = r
        return true
    }

    @Suppress("DEPRECATION")
    private class Screen(ctx: Context) : FrameLayout(ctx) {
        val icon = MarkGlyph(ctx)
        val page = SetupMessage(ctx, mark = icon)

        init {
            setBackgroundColor(BG)
            isClickable = true
            systemUiVisibility = SYSTEM_UI_FLAG_IMMERSIVE_STICKY or SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                SYSTEM_UI_FLAG_FULLSCREEN or SYSTEM_UI_FLAG_LAYOUT_STABLE
            addView(page)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) context.glassworks.screen.userActivity()
            return super.dispatchTouchEvent(ev)
        }
    }

    /** A still source mark. Busy and result colors belong only to the adjacent status dot. */
    internal class MarkGlyph(ctx: Context) : View(ctx) {
        var mark = ImprovDone.Mark.BLUETOOTH
            set(v) { if (field != v) { field = v; invalidate() } }
        private val d = ctx.resources.displayMetrics.density
        private val tile = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.TX }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            color = Glass.TX
            strokeWidth = 1.6f * d
        }
        private val path = Path()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (mark == ImprovDone.Mark.WIFI) { wifi(c, w, h); return }
            val cx = w / 2; val top = h * 0.24f; val bot = h * 0.76f; val r = w * 0.15f
            path.reset()
            path.moveTo(cx - r, h * 0.36f)
            path.lineTo(cx + r, h * 0.62f)
            path.lineTo(cx, bot)
            path.lineTo(cx, top)
            path.lineTo(cx + r, h * 0.38f)
            path.lineTo(cx - r, h * 0.64f)
            c.drawPath(path, stroke)
        }

        /** Three arcs over a dot, opening upward. */
        private fun wifi(c: Canvas, w: Float, h: Float) {
            val cx = w / 2; val cy = h * 0.70f
            for (i in 1..3) {
                val rr = w * (.03f + .1f * i)
                c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, 225f, 90f, false, stroke)
            }
            c.drawCircle(cx, cy, 1.9f * d, tile)
        }
    }

    companion object {
        private const val TAG = "Glassworks.Improv"
        val BG = Glass.BG
        val SKY = Glass.SKY
        val GREEN = Glass.GREEN
        val ROSE = Glass.ROSE
        val AMBER = Glass.AMBER
    }
}

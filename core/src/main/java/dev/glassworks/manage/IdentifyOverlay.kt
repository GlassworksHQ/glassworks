/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.platform.PanelAddress
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenReason
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.QuietMotion
import dev.glassworks.ui.dismissAction

/**
 * "Which panel is this?" from the Manage page: the panel's name across its own screen for a few seconds, over whatever it
 * shows, with a still Glassworks mark. A tap closes it. A screen that was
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
    private var view: FrameLayout? = null
    private var wasAsked = false
    private val end = Runnable { hide() }

    fun show(name: String): String? {
        if (!Settings.canDrawOverlays(context)) return manageText("manage.identify.blocked")
        if (screen.held) return manageText("manage.screen.none")
        main.post { up(name) }
        return null
    }

    private fun up(name: String) {
        if (saysWho() || screen.held) return
        val again = view != null
        remove(clearReadable = !again)
        // Turned off by someone, not by idling: back to that once the name is gone.
        if (!again) wasAsked = !screen.screenOn && screen.offByRequest
        lateinit var v: FrameLayout
        v = build(context, name, PanelAddress.now(context).orEmpty()) { if (view === v) hide() }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { OverlayWindow.add(wm, v, lp) }.onFailure {
            Log.w(AppManage.TAG, "can't show which panel this is", it)
            finish()
            return
        }
        screen.stayReadable(ScreenReason.IDENTIFY, true, keepOn = false)
        screen.wake(ScreenReason.IDENTIFY)
        view = v
        screen.onWake = {
            wasAsked = false
            // This window takes every tap. An urgent notification needs its buttons immediately.
            if (screen.held) remove()
        }
        val card = v.getChildAt(0)
        QuietMotion(v, { true }, { true }).enter(card)
        v.post { if (view === v) v.announceForAccessibility(v.contentDescription) }
        main.postDelayed(end, PanelScreen.IDENTIFY_MS)
    }

    /** The name goes; also when the service stops. */
    fun hide() {
        if (view == null) return
        val restoreDark = wasAsked && !inControl()
        remove(softly = !restoreDark && !saysWho(), clearReadable = !restoreDark)
        if (restoreDark) {
            screen.sleep(ScreenReason.IDENTIFY)
            screen.stayReadable(ScreenReason.IDENTIFY, false)
        }
        wasAsked = false
    }

    private fun finish() {
        screen.stayReadable(ScreenReason.IDENTIFY, false)
        if (wasAsked && !inControl()) screen.sleep(ScreenReason.IDENTIFY)
        wasAsked = false
    }

    private fun remove(softly: Boolean = false, clearReadable: Boolean = true) {
        main.removeCallbacks(end)
        screen.onWake = null
        if (clearReadable) screen.stayReadable(ScreenReason.IDENTIFY, false)
        view?.let { wm.takeDown(it, softly) }
        view = null
    }

    companion object {
        /** The overlay's view, also for the mock-ups. */
        fun build(context: Context, name: String, address: String, onClose: () -> Unit): FrameLayout {
            val look = OverlayLook.now(context)
            val g = Glass(context, look.colors)
            fun px(v: Int) = (v * g.dp).toInt()
            val config = context.resources.configuration
            val narrow = config.screenWidthDp < 680 && config.screenHeightDp >= 400
            val compact = config.screenHeightDp < 400 || config.screenWidthDp < 400
            val side = px(if (compact) 64 else if (narrow) 88 else 112)
            val mark = PlateStack(context, 60f, 60f, 9f).apply {
                setColors(look.glassAccent, Themes.mix(look.glassAccent, look.glass, .12f), look.glassAccent)
                // The mark's outline plates are white. Tint their alpha on pale glass.
                if (look.light) setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply {
                    colorFilter = PorterDuffColorFilter(look.glassAccent, PorterDuff.Mode.SRC_IN)
                })
                val at = PlateStack.Place(0f, 0f, side / 120f)
                plates.forEachIndexed { i, plate -> stacked(i, at, plate.pose) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val align = if (narrow) Gravity.CENTER_HORIZONTAL else Gravity.START
            val gap = px(if (compact) 12 else if (narrow) 20 else 36)
            val title = g.heading(if (narrow) 46f else 72f).apply {
                text = name
                gravity = align
                breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            }
            val words = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = align
                addView(title, LinearLayout.LayoutParams(-2, -2))
                if (address.isNotEmpty()) addView(g.text(if (narrow) 18f else 21f, look.glassMu).apply {
                    text = address
                    gravity = align
                    letterSpacing = .025f
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(12) })
            }
            val card = object : LinearLayout(context) {
                private val full = title.textSize
                private var lastWidth = 0
                private var lastHeight = 0

                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    // Reserve the address, then fit even a long panel name on the remaining lines.
                    val limit = minOf(MeasureSpec.getSize(widthMeasureSpec), px(if (narrow) 416 else 920))
                    val width = MeasureSpec.makeMeasureSpec(limit, if (narrow) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST)
                    val height = MeasureSpec.getSize(heightMeasureSpec)
                    var size = if (lastWidth == width && lastHeight == height) title.textSize else full
                    lastWidth = width
                    lastHeight = height
                    while (true) {
                        if (title.textSize != size) title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size)
                        super.onMeasure(width, MeasureSpec.UNSPECIFIED)
                        if ((measuredHeight <= height && title.lineCount <= 3) || size <= px(18)) break
                        size *= .9f
                    }
                }
            }.apply {
                orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = GlassPill.quiet(look, 30 * g.dp)
                val x = px(if (compact) 16 else if (narrow) 20 else 54)
                val y = px(if (compact) 16 else if (narrow) 30 else 36)
                setPadding(x, y, x, y)
                addView(mark, LinearLayout.LayoutParams(side, side).apply {
                    if (narrow) bottomMargin = gap else rightMargin = gap
                })
                addView(words, LinearLayout.LayoutParams(-2, -2))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            return FrameLayout(context).apply {
                val margin = px(16)
                setPadding(margin, margin, margin, margin)
                addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                contentDescription = listOf(name, address).filter { it.isNotEmpty() }.joinToString(", ")
                setOnClickListener { onClose() }
                dismissAction(onClose)
            }
        }
    }
}

/** A closing window owns any second quick tap. Its children stop accepting actions immediately. */
internal fun WindowManager.takeDown(root: ViewGroup, softly: Boolean, privateContent: Boolean = false) {
    fun remove() { runCatching { removeViewImmediate(root) } }
    val fading = root.getChildAt(0)
    fading.animate().cancel()
    // A code window fades only its tint. Never leave the digits visible after dismissal.
    if (privateContent) {
        val card = root.getChildAt(1)
        card.animate().cancel()
        card.visibility = View.INVISIBLE
    }
    if (!softly || !root.isAttachedToWindow || root.width == 0) return remove()
    root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    root.setOnClickListener(null)
    root.isClickable = true
    if (Motion.animatorsOn(root.context)) {
        val exit = fading.animate().alpha(0f).setDuration(180)
        if (!privateContent) exit.translationY(-6 * root.resources.displayMetrics.density)
        exit.start()
    } else fading.visibility = View.INVISIBLE
    Handler(Looper.getMainLooper()).postDelayed({ fading.animate().cancel(); remove() }, 200)
}

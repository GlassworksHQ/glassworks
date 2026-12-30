/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the lock as an Android view that a keyboard and TalkBack can open too. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * button-card's lock (`#overlay` with `#lock` in it): over the card while it's locked, so a touch reaches the card only
 * after the gesture `unlock` names. [lock] is the card's `lock:`.
 */
internal class ButtonCardLock(private val ctx: VitroCardContext, private val lock: JSONObject) : FrameLayout(ctx.context), DragControl {
    // The defaults are for options that aren't there: a blank one goes over them, and `ha-icon` draws nothing for it.
    private fun text(key: String, default: String) = if (lock.has(key)) (lock.opt(key) as? String).orEmpty() else default
    private val lockIcon = text("lock_icon", "mdi:lock-outline")
    private val unlockIcon = text("unlock_icon", "mdi:lock-open-outline")

    /** `duration * 1000`, as JavaScript multiplies: a number in quotes counts, and what isn't one is 0. */
    private val relockAfterMs: Long = (seconds() * 1000).toLong().coerceAtLeast(0L)

    private fun seconds(): Double {
        if (!lock.has("duration")) return 5.0
        val d = lock.opt("duration")
        return if (d is Number) d.toDouble() else if (d is String) HaFormat.jsNumber(d) ?: 0.0 else if (d == true) 1.0 else 0.0
    }

    private val unlock = text("unlock", "tap")
    private val keepIcon = lock.optBoolean("keep_unlock_icon", false)
    private val iconView = MdiIconView(ctx.context)
    private var locked = true
    val isLocked: Boolean get() = locked
    private val relock = guardedRunnable("tick") { setLocked(true) }

    /** The card failed: no relock waits. */
    fun stop() = removeCallbacks(relock)

    init {
        addView(iconView, (24f * ctx.dp).roundToInt().let { LayoutParams(it, it, Gravity.TOP or Gravity.END) })
        alpha = 0.5f
        iconView.tintColor = ctx.primaryInk
        showIcon(lockIcon)
        val detector = GestureDetector(ctx.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { if (unlock == "tap") tryUnlock(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { if (unlock == "double_tap") tryUnlock(); return true }
            override fun onLongPress(e: MotionEvent) { if (unlock == "hold") tryUnlock() }
        })
        @Suppress("ClickableViewAccessibility")
        setOnTouchListener { _, ev -> if (locked) detector.onTouchEvent(ev) || true else false }
        // Without touch (a keyboard, TalkBack), activating the locked card unlocks it: the overlay is a button
        // that says it's locked and offers "Unlock". Touch keeps the configured gesture.
        setOnClickListener { if (locked) guardedRunnable("click") { tryUnlock() }.run() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                if (locked) {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK, UNLOCK_LABEL))
                }
            }
        }
        accessibilityState()
    }

    private fun showIcon(name: String) {
        iconView.visibility = if (name.isBlank()) INVISIBLE else VISIBLE
        if (name.isNotBlank()) iconView.setIcon(name)
    }

    /** Locked: a focusable, clickable "Locked" button over the card. Unlocked: out of the way of the card. */
    private fun accessibilityState() {
        contentDescription = if (locked) LOCKED_LABEL else null
        isClickable = locked
        isFocusable = locked
        importantForAccessibility = if (locked) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The style of `styles.lock` ([decls]): its [color], [opacity] and [padding] (top, right, bottom, left), px, resolved by the card. */
    fun style(decls: Map<String, ButtonCardCss.Decl>, color: Int, opacity: Float, padding: List<Int>) {
        iconView.tintColor = color
        alpha = opacity
        setPadding(padding[3], padding[0], padding[1], padding[2])
        // A flex row: its start is the page's.
        val rtl = pageRtl(this)
        val h = when (decls["justify-content"]?.value?.trim()) {
            "left" -> Gravity.LEFT
            "right" -> Gravity.RIGHT
            "flex-start", "start" -> if (rtl) Gravity.RIGHT else Gravity.LEFT
            "center" -> Gravity.CENTER_HORIZONTAL
            else -> if (rtl) Gravity.LEFT else Gravity.RIGHT
        }
        val v = when (decls["align-items"]?.value?.trim()) {
            "flex-end", "end" -> Gravity.BOTTOM
            "center" -> Gravity.CENTER_VERTICAL
            else -> Gravity.TOP
        }
        (iconView.layoutParams as LayoutParams).gravity = h or v
    }

    override fun fingerAt(x: Float, y: Float) = DragControl.Finger.SLIDES.takeIf { locked } // not for a tap over the screensaver

    private fun tryUnlock() {
        if (ctx.scope.lookOnly) return ctx.scope.taps?.wake() ?: Unit
        val exemptions = lock.optJSONArray("exemptions")
        if (exemptions != null) {
            val user = ctx.haUser()
            val id = user.str("id"); val name = user.str("name")
            if (id == null || name == null) return
            val ok = (0 until exemptions.length()).any { i ->
                val e = exemptions.optJSONObject(i) ?: return@any false
                e.opt("user") == id || e.opt("username") == name
            }
            if (!ok) {
                ObjectAnimator.ofFloat(iconView, View.ALPHA, 1f, 0f, 1f).apply { duration = 1000; repeatCount = 2 }.start()
                return
            }
        }
        setLocked(false)
        removeCallbacks(relock)
        postDelayed(relock, relockAfterMs)
    }

    private fun setLocked(on: Boolean) {
        val changed = locked != on
        locked = on
        accessibilityState()
        if (changed) announceForAccessibility(if (on) LOCKED_LABEL else UNLOCKED_LABEL)
        showIcon(if (on) lockIcon else unlockIcon)
        iconView.animate().cancel()
        if (on) iconView.alpha = 1f
        else if (!keepIcon) iconView.animate().alpha(0f).setStartDelay(0).setDuration(1000).start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(relock)
        setLocked(true)
    }

    companion object {
        /** `padding: 8px 7px`, CSS px. */
        val PADDING = listOf(8f, 7f, 8f, 7f).map { ButtonCardCss.Length(it, "px") }
        private const val LOCKED_LABEL = "Locked"
        private const val UNLOCKED_LABEL = "Unlocked"
        private const val UNLOCK_LABEL = "Unlock"
    }
}

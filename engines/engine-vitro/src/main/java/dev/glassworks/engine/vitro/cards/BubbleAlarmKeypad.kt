/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import kotlin.math.roundToInt

/** Bubble Card 3.4.3 components/dropdown/keypad.js. No editable, saved state or code-bearing view text. */
internal class BubbleAlarmKeypad(
    private val ctx: VitroCardContext, mode: String, accent: Int, private val back: () -> Unit, private val submit: () -> Unit,
) : ViewGroup(ctx.context) {
    private val code = CharArray(16)
    private var count = 0
    private var locked = false
    private val title = HaText.ui("ui.card.alarm_control_panel.code")
    private val ink = ctx.cssVarColor("primary-text-color") ?: ctx.theme.primaryTextColor
    private val label = extLabel(ctx, ctx.scaledSp(14f), ctx.cssVarColor("secondary-text-color") ?: ctx.theme.secondaryTextColor).apply {
        gravity = Gravity.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        text = title
    }
    private val dots = object : View(context) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        var length = 0
        override fun onDraw(canvas: Canvas) {
            if (length == 0) return
            val step = minOf(18f * ctx.dp, width.toFloat() / length)
            for (i in 0 until length) {
                canvas.drawCircle(width / 2f + (i - (length - 1) / 2f) * step, height / 2f, 5f * ctx.dp, paint)
            }
        }
    }
    private val send: View
    private var shake: ObjectAnimator? = null
    private val again = Runnable {
        locked = false
        display()
    }

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        isSaveEnabled = false
        isFocusableInTouchMode = true
        contentDescription = title
        dots.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        dots.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(label)
        addView(dots)
        for (number in 1..9) digit(number)
        button(MdiIconView(context).apply { setIcon("mdi:arrow-left", ink) }, HaText.ui("ui.common.back"), ::erase)
        digit(0)
        val action = if (mode == "disarmed") HaText.ui("ui.card.alarm_control_panel.disarm")
            else HaText.ui("ui.card.alarm_control_panel.arm").ifEmpty { AlarmModes.label(mode) }
        send = button(MdiIconView(context).apply { setIcon("mdi:check", ink) }, action, submit, accent)
        display()
    }

    private fun digit(n: Int) {
        val number = extLabel(ctx, ctx.scaledSp(18f), ink, 600).apply {
            text = n.toString()
            gravity = Gravity.CENTER
        }
        button(number, n.toString(), { append(n) }, digit = true)
    }

    private fun button(
        face: View, name: String, press: () -> Unit, fill: Int = (ink and 0xffffff) or 0x1a000000, digit: Boolean = false,
    ): View {
        val key = object : FrameLayout(context) {
            // Read the digit on focus. On activation only the live region should speak the count.
            override fun sendAccessibilityEvent(eventType: Int) {
                if (digit && eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) return
                super.sendAccessibilityEvent(eventType)
            }

            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.className = "android.widget.Button"
            }
        }.apply {
            isSaveEnabled = false
            isFocusable = true
            contentDescription = name
            face.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            val size = px(if (face is MdiIconView) 24 else 52)
            addView(face, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
            applyHaRipple(this, 26f * ctx.dp, ctx.theme.dark)
            setOnGuardedClick { if (!locked && isAttachedToWindow) press() }
        }
        addView(key)
        return key
    }

    private fun display() {
        label.visibility = if (count == 0) VISIBLE else INVISIBLE
        dots.length = count
        dots.invalidate()
        dots.contentDescription = if (count == 0) title else "$title $count"
        send.isEnabled = count > 0 && !locked
        send.alpha = if (count == 0) .4f else 1f
    }

    private fun append(n: Int) {
        if (count == code.size) return
        code[count++] = '0' + n
        display()
    }

    private fun erase() {
        if (count == 0) return back()
        code[--count] = Char.MIN_VALUE
        display()
    }

    // Keep taps in the gaps inside the keypad without offering a click action on the group.
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        val digit = when (key) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> key - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> key - KeyEvent.KEYCODE_NUMPAD_0
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> null
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !locked && isAttachedToWindow) {
            when {
                digit != null -> append(digit)
                key == KeyEvent.KEYCODE_DEL -> erase()
                count > 0 -> submit()
            }
        }
        return true
    }

    /** Only the transport gets a string. Leave the dots in place while awaiting the reply. */
    fun consumeInto(data: JSONObject): Boolean {
        if (locked || count == 0 || !isAttachedToWindow) return false
        locked = true
        data.put("code", String(code, 0, count))
        code.fill(Char.MIN_VALUE)
        count = 0
        send.isEnabled = false
        return true
    }

    fun refused() {
        val dx = 6f * ctx.dp
        if (AnimatorScale.animating(context)) {
            shake = ObjectAnimator.ofFloat(dots, View.TRANSLATION_X, 0f, -dx, dx, -dx, dx, 0f).apply {
                duration = 400L
                start()
            }
        }
        ctx.main.postDelayed(again, 400L)
    }

    fun clear() {
        locked = true
        ctx.main.removeCallbacks(again)
        shake?.cancel()
        code.fill(Char.MIN_VALUE)
        count = 0
        display()
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    private fun px(css: Int) = (css * ctx.dp).roundToInt()

    // styles.css: the dropdown contributes 8 px on both ends, the keypad another 4 above and 12 below.
    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(resolveSize(px(212), w), resolveSize(px(320), h))
        fun exact(value: Int) = MeasureSpec.makeMeasureSpec(value, MeasureSpec.EXACTLY)
        label.measure(exact(measuredWidth), exact(px(40)))
        dots.measure(exact(measuredWidth), exact(px(40)))
        for (i in 2 until childCount) getChildAt(i).measure(exact(px(52)), exact(px(52)))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        label.layout(0, px(12), width, px(52))
        dots.layout(0, px(12), width, px(52))
        for (i in 0 until 12) {
            val x = (width - px(176)) / 2 + px(i % 3 * 62)
            val y = px(62 + i / 3 * 62)
            getChildAt(i + 2).layout(x, y, x + px(52), y + px(52))
        }
    }
}

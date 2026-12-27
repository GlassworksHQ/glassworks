/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Motion

private val T = Catalog("onboarding")

/**
 * What stands behind "More" on a step: the exact names, the rare ways and the reasons, for whoever asks. A card over the
 * whole screen with one way out. Closed, the focus is back where it was. Main thread.
 */
internal class SetupMore(context: Context) : FrameLayout(context) {
    /** One paragraph: [lead] in white, if there is one, then [text]. */
    data class Item(val lead: String?, val text: String)

    /** It opened (true) or closed: what's under it takes no focus meanwhile. */
    var onUp: (Boolean) -> Unit = {}

    /** How much of it is there, 0 to 1, as it comes and goes. */
    var onVeil: (Float) -> Unit = {}

    var up = false
        private set

    /** Where the card goes, in pixels, and how large everything on it is. */
    val area = RectF()
    var size = 1f

    private val veil = ColorDrawable(0xFF0A0B0F.toInt())
    private var part = 0f
    private var moving: ValueAnimator? = null

    private val pieces = SetupPieces(context)
    private val title = pieces.g.text(20f, Glass.TX, 650).apply { letterSpacing = -0.02f }
    private val items = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val close = pieces.quiet().apply { setOnClickListener { close() } }
    private var opener: View? = null
    private val card = LinearLayout(context)

    init {
        visibility = GONE
        background = veil
        // Beside the card is a way out too, as beside any of Android's own. TalkBack has the button.
        setOnClickListener { close() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        val p = pieces.px(24f)
        card.apply {
            orientation = LinearLayout.VERTICAL
            background = pieces.g.surface(24f, 0xFF171922.toInt(), 0x1FFFFFFF)
            isClickable = true
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(p, p, p, pieces.px(10f))
            addView(title)
            addView(ScrollView(context).apply { isVerticalFadingEdgeEnabled = true; addView(items) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = pieces.px(4f); bottomMargin = pieces.px(18f) })
            addView(close, LinearLayout.LayoutParams(-2, -2))
        }
        addView(card)
        at(0f)
    }

    private fun at(v: Float) {
        part = v
        veil.alpha = (.62f * v * 255 + .5f).toInt()
        card.alpha = v
        card.translationY = (1 - v) * pieces.px(16f)
        onVeil(v)
    }

    private fun go(to: Float, ms: Long, ease: (Float) -> Float, end: () -> Unit = {}) {
        moving?.cancel()
        moving = null
        if (!isAttachedToWindow || !Motion.animatorsOn(context)) { at(to); end(); return }
        val from = part
        moving = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener { at(from + (to - from) * ease(it.animatedFraction)) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (moving === animation) { moving = null; at(to); end() } }
            })
            start()
        }
    }

    fun show(words: String, what: List<Item>) {
        opener = rootView?.findFocus()
        title.text = words
        close.text = T("onboarding.close")
        items.removeAllViews()
        for (i in what) {
            i.lead?.takeIf { it.isNotEmpty() }?.let { items.addView(pieces.g.text(16f, Glass.TX, 600).apply { text = it }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pieces.px(14f) }) }
            items.addView(pieces.g.text(15f, Glass.MU).apply { text = i.text; setLineSpacing(0f, 1.18f); breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED; setPadding(0, 0, pieces.px(12f), 0) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pieces.px(if (i.lead.isNullOrEmpty()) 14f else 4f) })
        }
        visibility = VISIBLE
        up = true
        onUp(true)
        go(1f, COMES_MS, StageClock.OUT)
        close.requestFocus()
        title.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /** False when it wasn't open. */
    fun close(): Boolean {
        if (!up) return false
        val restoreFocus = hasFocus() || rootView.findFocus() == null
        up = false
        onUp(false)
        go(0f, GOES_MS, StageClock.LINEAR) { visibility = GONE }
        if (restoreFocus) opener?.takeIf { it.isShown }?.requestFocus()
        opener = null
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (up && event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) close(); return true }
        return super.dispatchKeyEvent(event)
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = !up // on its way out

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val own = MeasureSpec.makeMeasureSpec((minOf(area.width() / size, pieces.px(560f).toFloat())).toInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
        // The scroll gets what's left, so it says nothing of what it needs: measure it by its content first.
        val scroll = card.getChildAt(1) as ScrollView
        val p = scroll.layoutParams as LinearLayout.LayoutParams
        p.height = -2; p.weight = 0f
        card.measure(own, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val need = card.measuredHeight
        p.height = 0; p.weight = 1f
        card.measure(own, MeasureSpec.makeMeasureSpec(minOf(need, (area.height() / size).toInt()).coerceAtLeast(0), MeasureSpec.EXACTLY))
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        card.pivotX = 0f; card.pivotY = 0f
        card.scaleX = size; card.scaleY = size
        val x = (area.centerX() - card.measuredWidth * size / 2).toInt()
        val y = (area.centerY() - card.measuredHeight * size / 2).toInt()
        card.layout(x, y, x + card.measuredWidth, y + card.measuredHeight)
    }

    private companion object {
        const val COMES_MS = 380L
        const val GOES_MS = 200L
    }
}

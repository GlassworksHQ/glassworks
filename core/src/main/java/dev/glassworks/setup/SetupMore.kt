/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass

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

    val up get() = visibility == VISIBLE

    private val pieces = SetupPieces(context)
    private val title = pieces.g.text(20f, Glass.TX, 650).apply { letterSpacing = -0.02f }
    private val items = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val close = pieces.quiet().apply { setOnClickListener { close() } }
    private var opener: View? = null

    init {
        visibility = GONE
        setBackgroundColor(0x9E0A0B0F.toInt())
        // Beside the card is a way out too, as beside any of Android's own. TalkBack has the button.
        setOnClickListener { close() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        val p = pieces.px(24f)
        val card = LinearLayout(context).apply {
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
        addView(Middle(context, pieces.px(560f), pieces.px(16f), card), LayoutParams(-1, -1))
    }

    fun show(words: String, what: List<Item>) {
        opener = rootView?.findFocus()
        title.text = words
        close.text = T("onboarding.close")
        items.removeAllViews()
        for (i in what) {
            i.lead?.takeIf { it.isNotEmpty() }?.let { items.addView(pieces.g.text(16f, Glass.TX, 600).apply { text = it }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pieces.px(14f) }) }
            items.addView(pieces.g.text(15f, Glass.MU).apply { text = i.text; setLineSpacing(0f, 1.18f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pieces.px(if (i.lead.isNullOrEmpty()) 14f else 4f) })
        }
        visibility = VISIBLE
        onUp(true)
        close.requestFocus()
        title.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /** False when it wasn't open. */
    fun close(): Boolean {
        if (!up) return false
        visibility = GONE
        onUp(false)
        opener?.takeIf { it.isShown }?.requestFocus()
        opener = null
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (up && event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) close(); return true }
        return super.dispatchKeyEvent(event)
    }

    /** [card] in the middle, as wide as [widest] and as tall as it needs, with [edge] around it at the least. */
    private class Middle(context: Context, private val widest: Int, private val edge: Int, private val card: LinearLayout) : FrameLayout(context) {
        init { addView(card, LayoutParams(-1, -2, Gravity.CENTER)) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val own = MeasureSpec.makeMeasureSpec(minOf(widest, w - 2 * edge).coerceAtLeast(0), MeasureSpec.EXACTLY)
            // The scroll gets what's left, so it says nothing of what it needs: measure it by its content first.
            val scroll = card.getChildAt(1) as ScrollView
            val p = scroll.layoutParams as LinearLayout.LayoutParams
            p.height = -2; p.weight = 0f
            card.measure(own, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val need = card.measuredHeight
            p.height = 0; p.weight = 1f
            card.measure(own, MeasureSpec.makeMeasureSpec(minOf(need, h - 2 * edge).coerceAtLeast(0), MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
        }
    }
}

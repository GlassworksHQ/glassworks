/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/**
 * Holds an [IdleBlock]'s cards [insetPx] from its own edges. Cards taller than the room are shrunk
 * to fit, toward the edge the block stands on, so none is cut. With [shaded], a soft dark patch behind them keeps light
 * text readable on a bright photo: one small picture, made once per size and stretched, so a still block costs nothing.
 */
@SuppressLint("ViewConstructor") // made in code only
internal class IdleBlockFrame(
    private val cards: View,
    private val insetPx: Int,
    private val shaded: Boolean,
    /** What it is, for TalkBack: the view's name in Home Assistant. */
    about: CharSequence?,
) : ViewGroup(cards.context) {
    private var shade: Bitmap? = null
    private val area = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = SHADE }

    init {
        setWillNotDraw(!shaded)
        addView(cards)
        // Nobody uses the cards here. Core takes a gesture that starts on the screensaver, but a second finger, a key and
        // TalkBack come other ways: all stop at this frame, whatever the cards do with them on a dashboard.
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        cards.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = about
    }

    @SuppressLint("ClickableViewAccessibility") // nothing here to click
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = true
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = true
    override fun onInterceptHoverEvent(event: MotionEvent): Boolean = true

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        cards.measure(
            MeasureSpec.makeMeasureSpec((width - 2 * insetPx).coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val wanted = cards.measuredHeight
        val room = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) wanted
        else (MeasureSpec.getSize(heightMeasureSpec) - 2 * insetPx).coerceAtLeast(0)
        val scale = if (wanted > room && wanted > 0) room / wanted.toFloat() else 1f
        cards.scaleX = scale
        cards.scaleY = scale
        setMeasuredDimension(width, minOf(wanted, room) + 2 * insetPx)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        cards.pivotY = 0f
        val atLeft = left == 0
        val atRight = right == (parent as? View)?.width
        cards.pivotX = if (atLeft == atRight) cards.measuredWidth / 2f else if (atLeft) 0f else cards.measuredWidth.toFloat()
        cards.layout(insetPx, insetPx, insetPx + cards.measuredWidth, insetPx + cards.measuredHeight)
        if (!shaded) return
        // As wide as the cards are drawn: narrower than the block when they're shrunk.
        val start = cards.pivotX * (1f - cards.scaleX)
        val drawn = RectF(start, 0f, start + cards.measuredWidth * cards.scaleX + 2 * insetPx, height.toFloat())
        if (drawn == area && shade != null) return
        area.set(drawn)
        shade = if (drawn.isEmpty) null else patch((drawn.width() / SHRINK).toInt() + 1, (drawn.height() / SHRINK).toInt() + 1, insetPx / SHRINK.toFloat())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        shade?.let { canvas.drawBitmap(it, null, area, paint) }
    }

    private fun patch(w: Int, h: Int, inset: Float): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8).also {
        val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            maskFilter = BlurMaskFilter(inset * 0.5f, BlurMaskFilter.Blur.NORMAL)
        }
        Canvas(it).drawRoundRect(RectF(inset * 0.9f, inset * 0.9f, w - inset * 0.9f, h - inset * 0.9f), inset, inset, soft)
    }

    companion object {
        /** The shade's picture is this much smaller than the block: it's all blur. */
        private const val SHRINK = 8

        /** Dark enough that the cards' text ([withoutCardSurface]) reads on a white photo: 4.5 to 1, the gray too. */
        const val SHADE = 0x98000000.toInt()
    }
}

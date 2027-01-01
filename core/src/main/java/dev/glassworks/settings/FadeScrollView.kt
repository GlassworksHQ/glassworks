/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.ScrollView
import dev.glassworks.ui.Glass

/**
 * A vertical [ScrollView] over a solid [fadeColor] backdrop that draws its top and bottom edge fades as plain
 * [LinearGradient] rectangles in [dispatchDraw] rather than Android's built-in fading edge, avoiding the per-frame
 * `saveLayer` offscreen FBO copies that cause jank on low-memory GPUs while matching Android's scaled fade length near
 * both scroll ends and preserving [getVerticalFadingEdgeLength]. Main thread.
 */
internal class FadeScrollView(context: Context, private val fadeColor: Int = Glass.BG) : ScrollView(context) {
    private val topPaint = Paint()
    private val bottomPaint = Paint()
    private var topShader: LinearGradient? = null
    private var bottomShader: LinearGradient? = null
    private val fadeMatrix = Matrix()
    private var shaderLength = -1
    private var fadeLengthPx = 0

    private var touching = false
    private var lastScrollAt = -1L

    /** Invoked once on touch down so the host can lazily promote a scrollable page layer before scroll motion starts. */
    var onTouchStart: (() -> Unit)? = null

    /** Invoked shortly after touch and fling motion settle so the host can release its temporary scroll layer. */
    var onScrollIdle: (() -> Unit)? = null

    /** True while the user is actively dragging or the scroller has moved within [SCROLL_QUIET_MS]. */
    val isScrolling: Boolean
        get() = touching || (lastScrollAt >= 0L && SystemClock.uptimeMillis() - lastScrollAt < SCROLL_QUIET_MS)

    private val idleRelease = object : Runnable {
        override fun run() {
            if (touching) return
            val elapsed = if (lastScrollAt >= 0L) SystemClock.uptimeMillis() - lastScrollAt else Long.MAX_VALUE
            if (elapsed < SCROLL_LAYER_IDLE_MS) {
                postDelayed(this, SCROLL_LAYER_IDLE_MS - elapsed)
            } else {
                onScrollIdle?.invoke()
            }
        }
    }

    private fun scheduleIdleRelease() {
        removeCallbacks(idleRelease)
        postDelayed(idleRelease, SCROLL_LAYER_IDLE_MS)
    }

    /** Clears active scroll state immediately (for example on overlay hide or tab switch). */
    fun resetScrollState() {
        removeCallbacks(idleRelease)
        touching = false
        lastScrollAt = -1L
    }

    init {
        isVerticalFadingEdgeEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(idleRelease)
        touching = false
        lastScrollAt = -1L
        super.onDetachedFromWindow()
    }

    override fun setFadingEdgeLength(length: Int) {
        val clamped = length.coerceAtLeast(0)
        if (clamped == fadeLengthPx) return
        fadeLengthPx = clamped
        invalidate()
    }

    override fun getVerticalFadingEdgeLength(): Int = fadeLengthPx

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!touching) {
                    touching = true
                    removeCallbacks(idleRelease)
                    onTouchStart?.invoke()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                scheduleIdleRelease()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun fling(velocityY: Int) {
        if (velocityY != 0) {
            lastScrollAt = SystemClock.uptimeMillis()
            scheduleIdleRelease()
        }
        super.fling(velocityY)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt) {
            val now = SystemClock.uptimeMillis()
            if (touching || (lastScrollAt >= 0L && now - lastScrollAt < SCROLL_QUIET_MS)) {
                lastScrollAt = now
            }
        }
    }

    private fun ensureShaders(len: Int) {
        if (len == shaderLength) return
        shaderLength = len
        val clear = fadeColor and 0x00FFFFFF
        topShader = LinearGradient(0f, 0f, 0f, len.toFloat(), fadeColor, clear, Shader.TileMode.CLAMP)
        bottomShader = LinearGradient(0f, 0f, 0f, len.toFloat(), clear, fadeColor, Shader.TileMode.CLAMP)
        topPaint.shader = topShader
        bottomPaint.shader = bottomShader
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val len = fadeLengthPx
        if (len <= 0 || height <= 0 || width <= 0) return
        val child = getChildAt(0) ?: return
        val maxScroll = (child.height + paddingTop + paddingBottom - height).coerceAtLeast(0)
        if (maxScroll <= 0) return
        val topStrength = (scrollY.toFloat() / len).coerceIn(0f, 1f)
        val botStrength = ((maxScroll - scrollY).toFloat() / len).coerceIn(0f, 1f)
        if (topStrength <= 0f && botStrength <= 0f) return
        ensureShaders(len)
        val left = (scrollX + paddingLeft).toFloat()
        val right = (scrollX + width - paddingRight).toFloat()
        val viewTop = (scrollY + paddingTop).toFloat()
        val viewBottom = (scrollY + height - paddingBottom).toFloat()
        val drawLen = len.toFloat().coerceAtMost((viewBottom - viewTop) / 2f)
        if (drawLen <= 0f) return
        if (topStrength > 0f) {
            topShader?.let { shader ->
                fadeMatrix.setScale(1f, topStrength)
                fadeMatrix.postTranslate(0f, viewTop)
                shader.setLocalMatrix(fadeMatrix)
                canvas.drawRect(left, viewTop, right, viewTop + drawLen, topPaint)
            }
        }
        if (botStrength > 0f) {
            bottomShader?.let { shader ->
                fadeMatrix.setScale(1f, botStrength, 0f, len.toFloat())
                fadeMatrix.postTranslate(0f, viewBottom - len.toFloat())
                shader.setLocalMatrix(fadeMatrix)
                canvas.drawRect(left, viewBottom - drawLen, right, viewBottom, bottomPaint)
            }
        }
    }

    internal companion object {
        const val SCROLL_QUIET_MS = 450L
        const val SCROLL_LAYER_IDLE_MS = 600L
    }
}

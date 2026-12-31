/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.drawable.PictureDrawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.ui.Motion

/**
 * Where setup's words stand, and how they come and go (#1878): the old ones fade together, the new ones come in line
 * by line. [column] has them. On a large screen all of it is a little larger ([size]). Main thread.
 */
internal class SetupWords(context: Context, val column: SetupColumn) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density

    /** The step before, as it fades out over the one that comes in. */
    private val leaving = ImageView(context).apply { scaleType = ImageView.ScaleType.MATRIX; pivotX = 0f; pivotY = 0f; visibility = View.GONE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** The old ones fade, and the new ones come line by line. Else they come as one, at once in the old ones' place ([SetupMove.WORDS]). */
    var lines = true

    /** They're under the stack: they come from below, else from the right. */
    var under = false

    /** How large it all is; it's laid out for its place at this size. */
    var size = 1f
        set(v) { if (field != v) { field = v; scaleX = v; scaleY = v; requestLayout() } }

    /** The panel's screen is on. Off, the words are there at once. */
    var awake = true
        set(v) { if (field != v) { field = v; if (!v) { settle(); forget() } } }

    private val coming = ArrayList<View>()
    private val bounds = Rect()

    /** A second tap on the old question must not answer the new one. Keyboard and TalkBack clicks still work. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            for (part in coming) {
                if (part.alpha >= .15f || !part.isShown) continue
                part.getDrawingRect(bounds)
                offsetDescendantRectToMyCoords(part, bounds)
                if (bounds.contains((event.x - part.translationX).toInt(), (event.y - part.translationY).toInt())) return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    init {
        clipChildren = false
        pivotX = 0f
        pivotY = 0f
        addView(column, LayoutParams(-1, -1))
        addView(leaving, LayoutParams(-1, -1))
    }

    private fun moves() = awake && isShown && isAttachedToWindow && column.width > 0 && Motion.animatorsOn(context)

    /** What's there now, in case the draw that comes makes something else of it. No pixels: only what was drawn. */
    private var last: Picture? = null

    /** Where that was, and how large: the step that comes may have another place, and the old one doesn't go there with it. */
    private val was = FloatArray(3)

    fun remember() {
        was[0] = left.toFloat(); was[1] = top.toFloat(); was[2] = size
        last = if (!lines || !moves()) null else Picture().apply { column.draw(beginRecording(column.width, column.height)); endRecording() }
    }

    /** Nothing of it is kept: what was drawn may hold more than is on the screen now. */
    fun forget() {
        last = null
        leaving.animate().cancel()
        leaving.visibility = View.GONE
        leaving.setImageDrawable(null)
    }

    /** The one that [remember] saw is still there. */
    fun stays() { last = null }

    /** It's something else now: what [remember] saw fades. */
    fun letGo() {
        val p = last ?: return
        last = null
        leaving.setImageDrawable(PictureDrawable(p))
        stay()
        leaving.alpha = 1f
        leaving.visibility = View.VISIBLE
        leaving.animate().cancel()
        leaving.animate().alpha(0f).setDuration(GOES_MS).withEndAction { leaving.visibility = View.GONE; leaving.setImageDrawable(null) }.start()
    }

    private fun stay() {
        leaving.scaleX = was[2] / size; leaving.scaleY = was[2] / size
        leaving.translationX = (was[0] - left) / size; leaving.translationY = (was[1] - top) / size
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (leaving.visibility == View.VISIBLE) stay()
    }

    /** What's there now is new. [after]: when the first of it comes. */
    fun comeIn(after: Long = COMES_AFTER_MS) {
        settle()
        if (!moves()) return
        val parts = if (lines) column.parts else listOf(column)
        val far = (if (under) UNDER_DP else ASIDE_DP) * dp
        parts.forEachIndexed { i, v ->
            coming += v
            v.alpha = 0f
            if (under) v.translationY = far else v.translationX = far
            v.animate().alpha(1f).translationX(0f).translationY(0f).setStartDelay(after + APART_MS * minOf(i, MOST_APART)).setDuration(COMES_MS).setInterpolator(EASE).withLayer().start()
        }
    }

    /** Everything is where it belongs. */
    fun settle() {
        for (v in coming) { v.animate().cancel(); v.animate().startDelay = 0L; v.alpha = 1f; v.translationX = 0f; v.translationY = 0f }
        coming.clear()
    }

    /** Both of what comes and what goes ([SetupStage] has the moves beside them). Glassworks Pocket's words have the same. */
    companion object {
        const val COMES_MS = 460L
        const val APART_MS = 45L
        const val COMES_AFTER_MS = 130L
        const val GOES_MS = 140L
        private const val MOST_APART = 7
        private const val ASIDE_DP = 18f
        const val UNDER_DP = 14f
        val EASE = Interpolator { StageClock.OUT(it) }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupWordsTest {
    private val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test fun theSecondTapDoesNotAnswerTheNextQuestionWhileItIsInvisible() {
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val button = android.widget.Button(a).apply { text = "Continue" }
        val words = SetupWords(a, SetupColumn(a, emptyList(), listOf(button)))
        a.setContentView(words)
        ShadowLooper.idleMainLooper()
        val side = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        words.measure(side, side)
        words.layout(0, 0, 400, 400)
        var answers = 0
        button.setOnClickListener { answers++ }
        fun tap() {
            val rect = android.graphics.Rect()
            button.getDrawingRect(rect)
            words.offsetDescendantRectToMyCoords(button, rect)
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(1, 1, action, rect.exactCenterX(), rect.exactCenterY(), 0)
                words.dispatchTouchEvent(e)
                e.recycle()
            }
            ShadowLooper.idleMainLooper()
        }
        tap()
        assertEquals(1, answers)
        // A new step reuses the same button in the same place.
        button.text = "Join"
        button.setOnClickListener { answers++ }
        words.comeIn()
        assertEquals(0f, (button.parent as View).alpha, 0f)
        tap()
        assertEquals("another tap", 1, answers)
        button.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals("TalkBack still works", 2, answers)
        words.settle()
        tap()
        assertEquals(3, answers)
    }

    /** At the end, "Which dashboard opens first?" jumped to where "You're all set" goes, less than half as large, to fade out there (a film of #4484). */
    @Test fun whatGoesFadesWhereItWas() {
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val words = SetupWords(a, SetupColumn(a, listOf(View(a)), listOf(View(a))))
        val screen = FrameLayout(a).apply { addView(words) }
        a.setContentView(screen)
        fun place(x: Int, y: Int, w: Int, h: Int, size: Float) {
            words.size = size
            words.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            words.layout(x, y, x + w, y + h)
        }
        ShadowLooper.idleMainLooper()
        place(480, 20, 300, 280, 1.5f)
        words.remember()
        words.letGo()
        place(24, 290, 900, 180, 1f)
        val old = (0 until words.childCount).map(words::getChildAt).filterIsInstance<ImageView>().single()
        assertEquals(View.VISIBLE, old.visibility)
        // The picture keeps its own size, so its first pixel and the size of one say where all of it is.
        assertEquals("not fitted into the new place", ImageView.ScaleType.MATRIX, old.scaleType)
        val pixel = RectF(0f, 0f, 1f, 1f).also { old.matrix.mapRect(it); it.offset(old.left.toFloat(), old.top.toFloat()); words.matrix.mapRect(it); it.offset(words.left.toFloat(), words.top.toFloat()) }
        assertEquals(480f, pixel.left, .01f)
        assertEquals(20f, pixel.top, .01f)
        assertEquals(1.5f, pixel.width(), .01f)
    }
}

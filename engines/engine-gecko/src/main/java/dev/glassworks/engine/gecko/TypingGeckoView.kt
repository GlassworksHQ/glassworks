/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.glassworks.engine.countTyping
import dev.glassworks.platform.Platform
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells [typed], on the main thread, that somebody types in the page, in a frame of it too (#4190). Gecko's connection to the
 * on-screen keyboard is called on a thread of its own, and it makes a new one for each field and each time it restarts the input.
 */
@SuppressLint("ViewConstructor")
internal class TypingGeckoView(activity: Activity, private val typed: () -> Unit) : GeckoView(activity) {
    var capture: WebCapture? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) capture?.touch()
        return super.dispatchTouchEvent(event)
    }

    private val main = Handler(Looper.getMainLooper())
    private val waiting = AtomicBoolean()
    private val surfaceGuard = if (Platform.lostSurfaceCrashesSurfaceViews) LostSurfaceGuard(this) else null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        surfaceGuard?.attach()
    }

    override fun onDetachedFromWindow() {
        surfaceGuard?.detach()
        super.onDetachedFromWindow()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        capture?.cover(WebCapture.Cover.SCREEN, screenState == SCREEN_STATE_OFF)
        if (screenState == SCREEN_STATE_ON) surfaceGuard?.cameUp()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // GeckoView's constructor can get here before the guard is made.
        if (visibility == VISIBLE) surfaceGuard?.cameUp()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        surfaceGuard?.draw(canvas)
    }

    override fun onCreateInputConnection(attrs: EditorInfo): InputConnection? = super.onCreateInputConnection(attrs)?.countTyping {
        if (waiting.compareAndSet(false, true)) main.post { waiting.set(false); typed() }
    }
}

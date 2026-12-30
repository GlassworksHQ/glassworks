/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.device.ParityActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The window loses its surface [LOSSES] times while web views move in it, and the app lives (#4949), on an API 29
 * emulator. Each loss is HWUI's own: the window's buffer producer is disconnected, so a frame's buffer request fails, it
 * falls back to its scratch buffer, and the next frame gives the surface up. A real one waits 500 ms first. Here that same
 * frame's report waits instead: this test's callback comes before the guards' and sleeps. After each loss a frame has to
 * come again. It shows that the guard acts on a late frame and that its wait works, not that a buffer stalls. Run by hand.
 *
 * With `-e plain true` the views are GeckoView's own, without the guard: the process dies in `hwuiTask` within a few losses.
 */
class LostSurfaceGuardDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun webViewsThatMoveWhileTheSurfaceGoesDoNotCrashTheApp() {
        assumeTrue("Android 10 only", Build.VERSION.SDK_INT == 29)
        assumeTrue("hidden API access for this test", exemptHiddenApis())
        val plain = InstrumentationRegistry.getArguments().getString("plain") == "true"
        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as ParityActivity
        val run = Run(activity, plain)
        try {
            instrumentation.runOnMainSync(run::start)
            assertTrue("$LOSSES losses in time, had ${run.losses}", run.done.await(60, TimeUnit.SECONDS))
            assertNull(run.failure)
            assertEquals(LOSSES, run.losses)
        } finally {
            instrumentation.runOnMainSync { run.stop(); activity.root.removeAllViews() }
            activity.finish()
        }
    }

    private class Run(private val activity: ParityActivity, private val plain: Boolean) : Choreographer.FrameCallback {
        val done = CountDownLatch(1)
        @Volatile var losses = 0
        @Volatile var failure: Throwable? = null
        private val box = FrameLayout(activity)
        private var frames = 0
        private var drawn = 0
        private var broken = false
        private var stopped = false

        fun start() {
            repeat(VIEWS) { i ->
                box.addView(webView(), FrameLayout.LayoutParams(100, 100).apply { leftMargin = i % 4 * 110; topMargin = i / 4 * 110 })
            }
            activity.root.removeAllViews()
            activity.root.addView(box)
            Choreographer.getInstance().postFrameCallback(this)
        }

        /** The engine's own view, which no other module can name. No page: only its surface matters. */
        private fun webView(): View = if (plain) GeckoView(activity) else
            Class.forName("dev.glassworks.engine.gecko.TypingGeckoView")
                .getDeclaredConstructor(Activity::class.java, Function0::class.java).apply { isAccessible = true }
                .newInstance(activity, {}) as View

        override fun doFrame(now: Long) {
            if (stopped) return
            Choreographer.getInstance().postFrameCallback(this)
            runCatching { step() }.onFailure { failure = it; stop(); done.countDown() }
        }

        private fun step() {
            box.translationY = if (++frames % 2 == 0) 0f else 7f
            val window = windowSurface()
            if (broken) {
                if (window.isValid) return
                // Lost, and the app is still here. A new surface, and frames have to reach the screen again.
                broken = false
                losses++
                drawn = 0
                if (losses == LOSSES) { stop(); done.countDown(); return }
                activity.window.setFormat(if (losses % 2 == 0) PixelFormat.RGBX_8888 else PixelFormat.OPAQUE)
                return
            }
            if (!window.isValid) return
            box.viewTreeObserver.registerFrameCommitCallback { drawn++ }
            if (drawn < FRAMES_BETWEEN) return
            broken = true
            Surface::class.java.getDeclaredMethod("forceScopedDisconnect").apply { isAccessible = true }.invoke(window)
            box.viewTreeObserver.registerFrameCommitCallback { SystemClock.sleep(STALL_MS) }
        }

        fun stop() { stopped = true }

        private fun windowSurface(): Surface {
            val info = View::class.java.getDeclaredField("mAttachInfo").apply { isAccessible = true }.get(box)!!
            val root = info.javaClass.getDeclaredField("mViewRootImpl").apply { isAccessible = true }.get(info)!!
            return root.javaClass.getDeclaredField("mSurface").apply { isAccessible = true }.get(root) as Surface
        }
    }

    private companion object {
        const val VIEWS = 12
        const val LOSSES = 20
        const val FRAMES_BETWEEN = 10
        const val STALL_MS = 520L
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.device.ParityActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * A window whose surface Android dropped draws again with [SurfaceRecovery] (#1318), on an API 29 emulator.
 *
 * The device parity run caught Android 10 dropping a window's surface on CI's starved emulator: a buffer dequeue
 * timed out, the next frame's `reserveNext` failed, and `ThreadedRenderer.draw` got `SYNC_LOST_SURFACE` back. What it
 * does then is what [loseSurface] does here: turn the renderer off, release `ViewRootImpl`'s `Surface` and invalidate.
 * That can't be caused on purpose from an app, so this test puts the window in that state through the hidden fields
 * (allowed for this test process only, API 29). Then a plain window never commits another frame, and one holding a
 * view with [SurfaceRecovery] does within a second.
 *
 * Runs with `connectedAndroidTest` on an API 29 emulator, or alone:
 * `am instrument -w -e class dev.glassworks.engine.vitro.ui.SurfaceRecoveryDeviceTest dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner`.
 */
class SurfaceRecoveryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: ParityActivity

    private fun <T> onMain(block: () -> T): T {
        val out = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { out.set(runCatching(block)) }
        return out.get().getOrThrow()
    }

    @Before
    fun start() {
        // The hidden fields this test reaches are API 29's (ThreadedRenderer.draw, android10-release).
        assumeTrue("API 29 only", Build.VERSION.SDK_INT == 29)
        assumeTrue("hidden API access for this test", exemptHiddenApis())
        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ParityActivity
    }

    @After
    fun finish() {
        if (::activity.isInitialized) {
            onMain { activity.root.removeAllViews() }
            activity.finish()
        }
    }

    /** What Android 10 leaves a window in after a lost surface: no frame comes again, whatever changes. */
    @Test
    fun aWindowWhoseSurfaceWasDroppedDrawsNoMore() {
        val view = show(View(activity))
        assertTrue("a first frame", awaitFrame(view, 5_000))
        onMain { loseSurface(view) }
        assertFalse("no frame after the surface went", awaitFrame(view, 3_000))
        onMain { view.setBackgroundColor(Color.RED); view.requestLayout() }
        assertFalse("no frame after a change and a layout pass either", awaitFrame(view, 3_000))
    }

    @Test
    fun surfaceRecoveryAsksForANewSurface() {
        val view = show(View(activity))
        val recovery = SurfaceRecovery(view)
        onMain { recovery.attach() }
        try {
            assertTrue("a first frame", awaitFrame(view, 5_000))
            onMain { loseSurface(view) }
            assertTrue("a frame after the surface went, without any change", awaitFrame(view, 3_000))
            // And again: each loss is recovered from, not only the first.
            onMain { loseSurface(view) }
            onMain { view.setBackgroundColor(Color.RED) }
            assertTrue("a frame after a second loss", awaitFrame(view, 3_000))
        } finally {
            onMain { recovery.detach() }
        }
    }

    /** VitroView installs the recovery on itself: a Vitro page in a window whose surface went draws again. */
    @Test
    fun vitroViewRecoversItsWindow() {
        val vitro = onMain {
            VitroView(activity, dev.glassworks.engine.vitro.data.EntityStore(), Color.BLACK).also {
                activity.root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        assertTrue("a first frame", awaitFrame(vitro, 5_000))
        onMain { loseSurface(vitro) }
        assertTrue("a frame after the surface went", awaitFrame(vitro, 3_000))
    }

    /**
     * #5481: one change, whose frame fails, on a queue that is fine again right after: a panel that wakes. Nothing else draws.
     * The frame reports late, as one does that waited 500 ms for its buffer: this test's callback comes first and sleeps.
     */
    @Test
    fun theOnlyFrameOfAStillPageFails() {
        val view = object : View(activity) {
            private val recovery = SurfaceRecovery(this)
            override fun onAttachedToWindow() { super.onAttachedToWindow(); recovery.attach() }
            override fun onDetachedFromWindow() { recovery.detach(); super.onDetachedFromWindow() }
        }
        show(view)
        assertTrue("a first frame", awaitFrame(view, 5_000))
        Thread.sleep(500)
        var failed = false
        val fail = android.view.ViewTreeObserver.OnPreDrawListener {
            if (!failed) Surface::class.java.getDeclaredMethod("forceScopedDisconnect").apply { isAccessible = true }.invoke(windowSurface(view))
            failed = true
            true
        }
        onMain {
            view.viewTreeObserver.addOnPreDrawListener(fail)
            view.viewTreeObserver.registerFrameCommitCallback { SystemClock.sleep(520) }
            view.setBackgroundColor(Color.RED)
        }
        val from = SystemClock.uptimeMillis()
        var red = false
        while (!red && SystemClock.uptimeMillis() - from < 10_000) {
            Thread.sleep(1_000)
            // On the screen, not in the view.
            val shot = instrumentation.uiAutomation.takeScreenshot()
            red = shot != null && shot.getPixel(shot.width / 2, shot.height / 2) == Color.RED
        }
        Log.i("SurfaceStuck", "shown=$red after=${SystemClock.uptimeMillis() - from} failed=$failed")
        onMain { view.viewTreeObserver.removeOnPreDrawListener(fail) }
        assertTrue("the frame failed", failed)
        assertTrue("the change reached the screen", red)
    }

    private fun windowSurface(view: View): Surface {
        val attachInfo = field(View::class.java, "mAttachInfo").get(view)!!
        val root = field(attachInfo.javaClass, "mViewRootImpl").get(attachInfo)!!
        return field(root.javaClass, "mSurface").get(root) as Surface
    }

    private fun show(view: View): View = onMain {
        view.setBackgroundColor(Color.BLUE)
        activity.root.removeAllViews()
        activity.root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        view
    }

    /** Whether [view]'s window commits a frame within [ms], one asked for now. */
    private fun awaitFrame(view: View, ms: Long): Boolean {
        val done = CountDownLatch(1)
        onMain {
            view.viewTreeObserver.registerFrameCommitCallback { done.countDown() }
            view.invalidate()
        }
        return done.await(ms, TimeUnit.MILLISECONDS)
    }

    /**
     * ThreadedRenderer.draw on `SYNC_LOST_SURFACE` (android10-release): `setEnabled(false)`,
     * `mViewRootImpl.mSurface.release()`, `mViewRootImpl.invalidate()`.
     */
    private fun loseSurface(view: View) {
        val attachInfo = field(View::class.java, "mAttachInfo").get(view)!!
        val renderer = field(attachInfo.javaClass, "mThreadedRenderer").get(attachInfo)!!
        method(renderer.javaClass, "setEnabled", Boolean::class.javaPrimitiveType!!).invoke(renderer, false)
        val root = view.rootView.parent
        (field(root.javaClass, "mSurface").get(root) as android.view.Surface).release()
        method(root.javaClass, "invalidate").invoke(root)
    }

    private fun field(c: Class<*>, name: String): java.lang.reflect.Field {
        var k: Class<*>? = c
        while (k != null) {
            runCatching { return k.getDeclaredField(name).apply { isAccessible = true } }
            k = k.superclass
        }
        throw NoSuchFieldException(name)
    }

    private fun method(c: Class<*>, name: String, vararg types: Class<*>): java.lang.reflect.Method {
        var k: Class<*>? = c
        while (k != null) {
            runCatching { return k.getDeclaredMethod(name, *types).apply { isAccessible = true } }
            k = k.superclass
        }
        throw NoSuchMethodException(name)
    }
}

/** Lets this test process reach hidden fields (API 28 and 29): VMRuntime.setHiddenApiExemptions, reached reflectively. */
internal fun exemptHiddenApis(): Boolean = runCatching {
    val forName = Class::class.java.getDeclaredMethod("forName", String::class.java)
    val getDeclaredMethod = Class::class.java.getDeclaredMethod("getDeclaredMethod", String::class.java, arrayOf<Class<*>>()::class.java)
    val runtime = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
    val getRuntime = getDeclaredMethod.invoke(runtime, "getRuntime", null) as java.lang.reflect.Method
    val exempt = getDeclaredMethod.invoke(runtime, "setHiddenApiExemptions", arrayOf(Array<String>::class.java)) as java.lang.reflect.Method
    exempt.invoke(getRuntime.invoke(null), arrayOf("L"))
    true
}.getOrDefault(false)

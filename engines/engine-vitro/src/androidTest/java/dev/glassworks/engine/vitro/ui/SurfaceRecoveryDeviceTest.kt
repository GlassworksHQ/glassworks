/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Intent
import android.graphics.Color
import android.os.Build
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
     * #2946: a window whose buffer queue never drains, as when the window manager holds a resized window's layer back
     * until it draws (CI's job 154703925531). Here the layer leaves SurfaceFlinger's tree behind the window manager's
     * back, so a relayout hands back the same detached layer and queue: relayouts alone never bring a frame to the
     * screen, the loop CI logged.
     */
    @Test
    fun relayoutsAloneDontBringAStuckQueueBack() {
        val view = show(View(activity))
        val recovery = SurfaceRecovery(view, commits = false)
        onMain { recovery.attach() }
        try {
            assertTrue("a first frame", awaitFrame(view, 5_000))
            onMain { hideLayer(view) }
            assertTrue("the queue starves", awaitStall(view, 10_000))
            assertFalse("relayouts bring no frame for 10 s", awaitFrame(view, 10_000, keepAsking = true))
        } finally {
            onMain { recovery.detach() }
        }
    }

    /** #2946's fix: relayouts that commit nothing lead to a new surface, whose frames reach the screen. */
    @Test
    fun aStuckQueueGetsANewSurface() {
        val view = show(View(activity))
        val recovery = SurfaceRecovery(view)
        onMain { recovery.attach() }
        try {
            assertTrue("a first frame", awaitFrame(view, 5_000))
            onMain { hideLayer(view) }
            assertTrue("the queue starves", awaitStall(view, 10_000))
            assertTrue("a frame on a new surface", awaitFrame(view, 20_000, keepAsking = true))
        } finally {
            onMain { recovery.detach() }
        }
    }

    /** The same through VitroView, which attaches its own recovery. */
    @Test
    fun vitroViewGetsANewSurfaceForAStuckQueue() {
        val vitro = onMain {
            VitroView(activity, dev.glassworks.engine.vitro.data.EntityStore(), Color.BLACK).also {
                activity.root.removeAllViews()
                activity.root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        assertTrue("a first frame", awaitFrame(vitro, 5_000))
        onMain { hideLayer(vitro) }
        assertTrue("the queue starves", awaitStall(vitro, 10_000))
        assertTrue("a frame on a new surface", awaitFrame(vitro, 20_000, keepAsking = true))
    }

    /**
     * Takes [view]'s window layer out of SurfaceFlinger's tree, which then latches none of its buffers: the queue fills
     * and its dequeues time out, as when the window manager holds a resized window's layer back. Hiding it isn't enough
     * (API 29 still latches a hidden layer's buffers: the first run's commits kept coming).
     */
    private fun hideLayer(view: View) {
        val root = view.rootView.parent
        val sc = field(root.javaClass, "mSurfaceControl").get(root) as android.view.SurfaceControl
        android.view.SurfaceControl.Transaction().reparent(sc, null).apply()
    }

    /** Asks for frames until none has committed for 2 s in a row (the queue full and its dequeues timing out), within [ms]. */
    private fun awaitStall(view: View, ms: Long): Boolean {
        val end = android.os.SystemClock.uptimeMillis() + ms
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (!awaitFrame(view, 2_000)) return true
        }
        return false
    }

    private fun show(view: View): View = onMain {
        view.setBackgroundColor(Color.BLUE)
        activity.root.removeAllViews()
        activity.root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        view
    }

    /**
     * Whether [view]'s window commits a frame within [ms], one asked for now. With [keepAsking], a change and a layout
     * pass every 250 ms meanwhile, as a live dashboard does (an invalidated view that never drew ignores the next one).
     */
    private fun awaitFrame(view: View, ms: Long, keepAsking: Boolean = false): Boolean {
        val done = CountDownLatch(1)
        onMain {
            view.viewTreeObserver.registerFrameCommitCallback { done.countDown() }
            view.invalidate()
        }
        if (!keepAsking) return done.await(ms, TimeUnit.MILLISECONDS)
        val end = android.os.SystemClock.uptimeMillis() + ms
        var n = 0
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (done.await(250, TimeUnit.MILLISECONDS)) return true
            onMain {
                view.setBackgroundColor(if (n++ % 2 == 0) Color.RED else Color.BLUE)
                view.viewTreeObserver.registerFrameCommitCallback { done.countDown() }
                view.requestLayout()
            }
        }
        return false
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

    /** Lets this test process reach hidden fields (API 28 and 29): VMRuntime.setHiddenApiExemptions, reached reflectively. */
    private fun exemptHiddenApis(): Boolean = runCatching {
        val forName = Class::class.java.getDeclaredMethod("forName", String::class.java)
        val getDeclaredMethod = Class::class.java.getDeclaredMethod("getDeclaredMethod", String::class.java, arrayOf<Class<*>>()::class.java)
        val runtime = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
        val getRuntime = getDeclaredMethod.invoke(runtime, "getRuntime", null) as java.lang.reflect.Method
        val exempt = getDeclaredMethod.invoke(runtime, "setHiddenApiExemptions", arrayOf(Array<String>::class.java)) as java.lang.reflect.Method
        exempt.invoke(getRuntime.invoke(null), arrayOf("L"))
        true
    }.getOrDefault(false)
}

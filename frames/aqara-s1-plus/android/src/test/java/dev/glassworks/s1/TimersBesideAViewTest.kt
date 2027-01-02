/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.i18n.Language
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.Sound
import dev.glassworks.testing.FreshFrames
import dev.glassworks.timers.BoardView
import dev.glassworks.timers.EdgePillView
import dev.glassworks.ui.Mockup
import java.time.Duration
import java.util.concurrent.CompletableFuture
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * A notification's view takes half of the screen while timers are up: they sit whole in the half that still shows the
 * dashboard, and go back when it closes. In the real MainActivity. `-Ps1MockupDir=<dir>` keeps the pictures.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class TimersBesideAViewTest {
    @get:Rule val frames = FreshFrames()

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        TimerBoard.reset()
        Language.reset()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
    }

    private val running = listOf(
        TimerBoard.Entry("k", "Kartoffelgratin", 2_700, 1_510, true), TimerBoard.Entry("e", "Eier", 420, 220, true), TimerBoard.Entry("t", "Tee", 300, 130, true),
    )

    private inner class Scene(val h: GeckoPinHarness, val center: NotificationCenter) {
        val root = h.rootChildren().first().parent as FrameLayout
        val timers = h.rootChildren().filterIsInstance<TimerOverlay>().single()
        val notes = h.rootChildren().filterIsInstance<NotificationOverlay>().single()
        val dock get() = timers.getChildAt(1) as ViewGroup

        /** One frame: Robolectric's window never shows, so it lays nothing out by itself. */
        fun frame() {
            Mockup.layout(root, root.width, root.height)
            h.advance(16)
        }

        fun frames(ms: Int) = repeat(ms / 16 + 1) { frame() }

        private fun shown(): List<View> = (0 until dock.childCount).map(dock::getChildAt).filter { it.visibility == View.VISIBLE }
        val isBoard get() = shown().singleOrNull() is BoardView
        val named get() = (shown().singleOrNull() as? BoardView)?.timers?.map { it.label } ?: shown().map { (it as EdgePillView).timer!!.label }

        /** What can be seen of the timers, in the window. */
        fun body() = RectF().apply { for (v in shown()) union(dock.x + v.left, dock.y + v.top, dock.x + v.right, dock.y + v.bottom) }

        fun open() {
            center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","size":"half"}""")
            h.idle()
        }

        fun close() {
            assertTrue(notes.back())
            h.idle()
        }

        fun save(name: String) { if (Mockup.dir != null) Mockup.save(name, root, root.width, root.height) }
    }

    /**
     * A window of [w] x [tall] dp. Robolectric puts a title bar over it: 64 dp on a tablet, else 56 on an upright one and 48 on
     * a wide one.
     */
    private fun window(w: Int, tall: Int, density: String) {
        val wide = w > tall + 64
        val bar = if (minOf(w, tall) >= 600) 64 else if (wide) 48 else 56
        RuntimeEnvironment.setQualifiers("w${w}dp-h${tall + bar}dp-${if (wide) "land" else "port"}-$density")
    }

    private fun scene(block: Scene.() -> Unit) = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        h.advance(1_000)
        h.loading.visibility = View.GONE // the view's own page would be there
        val hub = ((h.app as KioskApp).glassworks.app as S1Panes).notifications
        val center = NotificationCenter(
            NotificationStore({ 0L }),
            object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                    hub.update { it.copy(cards = cards, page = page, list = list) }
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            },
            report = {}, doNotDisturb = { false }, haBase = { "http://192.0.2.10:8123" }, now = { 0L },
            schedule = { _, _ -> CompletableFuture<Unit>() },
        )
        hub.attach(center)
        try {
            Scene(h, center).apply {
                root.addView(View(h.activity).apply { setBackgroundColor(Color.rgb(10, 125, 79)) }, 1, FrameLayout.LayoutParams(-1, -1))
                notes.capturePage = { done ->
                    val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                    Canvas(b).apply {
                        drawColor(Color.rgb(39, 70, 144))
                        drawText("Dashboard", 20f, root.height / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = root.height / 16f })
                    }
                    done(b)
                }
            }.block()
        } finally {
            hub.detach(center)
        }
    }

    /** On a [w] x [h] dp screen at each density, with one, two and three timers, running and finished. [right]: where the view comes. */
    private fun fits(w: Int, h: Int, right: Boolean) {
        for (density in listOf("mdpi", "hdpi", "xhdpi")) for (count in 1..3) for (finished in listOf(false, true)) {
            window(w, h, density)
            val scale = RuntimeEnvironment.getApplication().resources.displayMetrics.density
            Language.setProfile("de")
            val at = "${w}x$h-$density-$count-${if (finished) "finished" else "running"}"
            scene {
                assertEquals("$at: the window", w * scale to h * scale, root.width.toFloat() to root.height.toFloat())
                val names = running.take(count).map { it.name }
                TimerBoard.update(running.take(count))
                if (finished) {
                    for (e in running.take(count)) TimerBoard.finished(e.name, id = e.id)
                    TimerBoard.update(emptyList())
                }
                timers.refresh()
                frames(600)
                open()
                frames(600)
                save("half-$at")
                val free = if (right) RectF(0f, 0f, root.width / 2f, root.height.toFloat()) else RectF(0f, 0f, root.width.toFloat(), root.height / 2f)
                val body = body()
                assertTrue("$at: $body is whole in $free", free.contains(body) && body.left >= 11 * scale && body.top in 11 * scale..19 * scale)
                assertEquals("$at: in its middle", free.centerX(), body.centerX(), 1.5f)
                assertTrue("$at: over the dashboard's picture", timers.z > notes.z)
                assertEquals("$at: every one of them", names.toSet(), named.toSet())
                if (finished) return@scene // it takes the screen when the view goes
                close()
                frames(600)
                assertEquals("$at: back in the middle", root.width / 2f, body().centerX(), 1.5f)
                assertEquals("$at: as it was", count == 3, isBoard)
                assertTrue("$at: and under the notifications", timers.z < notes.z)
            }
            TimerBoard.reset()
        }
    }

    @Test fun onASmallSquarePanel() = fits(480, 480, right = true)
    @Test fun onTheS1() = fits(960, 480, right = true)
    @Test fun onATablet() = fits(1280, 800, right = true)
    @Test fun onAnUprightPhone() = fits(360, 780, right = false)

    /** It glides there and back. Two that don't fit side by side become the board, which fades in where it belongs. */
    @Test fun nothingJumps() {
        window(480, 480, "mdpi")
        for (count in 1..2) {
            scene {
                TimerBoard.update(running.drop(1).take(count))
                timers.refresh()
                frames(600)
                for (turn in listOf(::open, ::close)) {
                    val before = body()
                    turn()
                    var last = before
                    val far = 120f
                    var moved = 0f
                    repeat(40) {
                        frame()
                        val now = body()
                        val step = abs(now.centerX() - last.centerX())
                        val reshaped = abs(now.width() - last.width()) > 1
                        if (dock.alpha > 0.1f) {
                            assertTrue("$count: ${last.centerX()} -> ${now.centerX()} in one frame", step < far / 3 && !reshaped)
                            moved += step
                        }
                        last = now
                    }
                    assertEquals("$count: all the way", far, abs(last.centerX() - before.centerX()), 1.5f)
                    assertEquals("$count: straight there, or unseen", if (count == 1) far else 0f, moved, 3f)
                    assertEquals(1f, dock.alpha, 0f)
                }
            }
            TimerBoard.reset()
        }
    }

    /** With the timers' own rule for where a view can come from: whichever part it leaves is theirs. */
    @Test fun whicheverSideTheViewComesFrom() {
        window(800, 800, "mdpi")
        for (count in listOf(2, 3)) scene {
            TimerBoard.update(running.take(count))
            timers.refresh()
            frames(600)
            val w = root.width
            val h = root.height
            for (dialog in listOf(android.graphics.Rect(w / 2, 0, w, h), android.graphics.Rect(0, 0, w / 2, h), android.graphics.Rect(0, h / 2, w, h), android.graphics.Rect(0, 0, w, h / 2))) {
                val free = NotificationOverlay.besideDialog(dialog, w, h)
                assertTrue("$dialog leaves $free", !android.graphics.Rect.intersects(dialog, free) && free.width() * free.height() == w * h / 2)
                timers.beside(free, true)
                frames(600)
                val body = body()
                assertTrue("$body in $free", RectF(free).contains(body))
                assertEquals(free.exactCenterX(), body.centerX(), 1.5f)
                assertTrue("at its top", body.top - free.top in 11f..19f)
            }
            timers.beside(null, true)
            frames(600)
            assertEquals(w / 2f, body().centerX(), 1.5f)
        }
    }

    /** The screen turns while the view is open: the view takes another half, and the timers follow into the one it leaves. */
    @Test fun theyFollowAViewThatChangesItsSize() {
        window(960, 480, "mdpi")
        for (count in 1..3) {
            scene {
                TimerBoard.update(running.take(count))
                timers.refresh()
                frames(600)
                open()
                frames(600)
                for ((w, h) in listOf(300 to 480, 640 to 320, 480 to 480, 960 to 480)) {
                    // The root itself gets the size, or the window would lay it out at its own again between two frames.
                    root.layoutParams = root.layoutParams.also { it.width = w; it.height = h }
                    repeat(60) { Mockup.layout(root, w, h); this.h.advance(16) }
                    assertEquals("the size holds", w to h, notes.width to notes.height)
                    val free = if (w >= h) RectF(0f, 0f, w / 2f, h.toFloat()) else RectF(0f, 0f, w.toFloat(), h / 2f)
                    val body = body()
                    assertTrue("$count at ${w}x$h: $body is whole in $free", body.width() > 0 && free.contains(body))
                    assertEquals("$count at ${w}x$h: in its middle", free.centerX(), body.centerX(), 1.5f)
                }
            }
            TimerBoard.reset()
        }
    }

    /** The view comes while a finger holds the timers: dropped anywhere, they go where the dashboard still shows. */
    @Test fun aViewThatComesInTheMiddleOfADrag() {
        window(960, 480, "mdpi")
        try {
            scene {
                TimerBoard.update(running.take(1))
                timers.refresh()
                frames(600)
                val from = body()
                fun touch(action: Int, x: Float, y: Float) {
                    val at = android.os.SystemClock.uptimeMillis()
                    val e = android.view.MotionEvent.obtain(at, at, action, x, y, 0)
                    timers.dispatchTouchEvent(e)
                    e.recycle()
                }
                touch(android.view.MotionEvent.ACTION_DOWN, from.centerX(), from.centerY())
                touch(android.view.MotionEvent.ACTION_MOVE, 800f, 400f)
                frame()
                open()
                frames(600)
                touch(android.view.MotionEvent.ACTION_MOVE, 820f, 410f)
                touch(android.view.MotionEvent.ACTION_UP, 820f, 410f)
                frames(1_200)
                val body = body()
                assertTrue("$body", RectF(0f, 0f, 480f, 480f).contains(body))
                assertEquals(240f, body.centerX(), 1.5f)
                close()
                frames(1_200)
                assertTrue("the spot they were dropped at is theirs again: ${body()}", body().centerX() > 700 && body().centerY() > 350)
            }
        } finally {
            RuntimeEnvironment.getApplication().getSharedPreferences("timers", 0).edit().clear().commit()
        }
    }

    /** Somewhere the person dragged them: they come back there. Hidden ones move as the edge chip they are. */
    @Test fun theirOwnSpotAndHiddenTimersComeBackToo() {
        window(960, 480, "mdpi")
        RuntimeEnvironment.getApplication().getSharedPreferences("timers", 0).edit().putString("anchor", "BOTTOM_RIGHT").commit()
        try {
            scene {
                TimerBoard.update(running.take(1))
                timers.refresh()
                frames(600)
                val own = body()
                assertTrue("$own", own.right > root.width - 20 && own.bottom > root.height - 20)
                open()
                frames(600)
                assertEquals(root.width / 4f, body().centerX(), 1.5f)
                timers.getChildAt(2).performClick() // Hide timers
                frames(600)
                val chip = timers.getChildAt(3)
                assertEquals("the chip", root.width / 4f, chip.x + chip.width / 2f, 1.5f)
                close()
                frames(600)
                assertTrue("at its edge", chip.x + chip.width > root.width - 20)
                chip.performClick()
                frames(600)
                assertEquals(own, body())
            }
        } finally {
            RuntimeEnvironment.getApplication().getSharedPreferences("timers", 0).edit().clear().commit()
        }
    }
}

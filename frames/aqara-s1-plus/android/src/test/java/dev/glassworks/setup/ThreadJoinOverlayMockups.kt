package dev.glassworks.setup

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Thread join sheet (#2824): beside the text on a wide screen, above it on a portrait panel (the NSPanel Pro 120's
 * 750×1334 at 240 dpi, 500 dp wide), and never cut off. The fit tests always run; the PNGs only when asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ThreadJoinOverlayMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadJoinOverlayMockups {
    @get:org.junit.Rule val light = dev.glassworks.ui.LightInPlace()
    @Before fun interFromSources() = Mockup.interFromSources()

    private val url = "http://192.0.2.10:8099/thread"
    private val now = 1_000_000L

    private fun overlay(s: ThreadJoin.State, w: Int, h: Int): ThreadJoinOverlay {
        val a = Mockup.activity()
        val o = ThreadJoinOverlay(a, dev.glassworks.frame.Input.TOUCH)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.render(s, url, now)
        Mockup.idle()
        Mockup.layout(o, w, h)
        return o
    }

    private fun bounds(o: View, v: View): Rect = Rect().also { r ->
        v.getDrawingRect(r)
        (o as ViewGroup).offsetDescendantRectToMyCoords(v, r)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun qr(o: ThreadJoinOverlay) = views(o).filterIsInstance<ImageView>().single()
    private fun body(o: ThreadJoinOverlay) = views(o).filterIsInstance<TextView>().single { it.text.startsWith("Sign in as") }

    /** Everything the sheet shows lies inside the screen. */
    private fun assertFits(o: ThreadJoinOverlay, w: Int, h: Int) {
        val screen = Rect(0, 0, w, h)
        for (v in views(o).filter { it !== o && it.visibility == View.VISIBLE }) {
            val r = bounds(o, v)
            assertTrue("$v at $r is cut off on a $w×$h screen", screen.contains(r))
        }
    }

    @Test
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun portraitStacksTheQrCodeAboveTheText() {
        val (w, h) = 750 to 1334
        val o = overlay(ThreadJoin.State.NeedsAdmin(now + 60_000, "not an administrator"), w, h)
        assertFits(o, w, h)
        val qr = bounds(o, qr(o))
        val text = bounds(o, body(o))
        assertTrue("the QR code $qr above the text $text", qr.bottom <= text.top)
        assertTrue("the QR code is square and at least 150 dp: $qr", qr.width() == qr.height() && qr.width() >= 150 * o.resources.displayMetrics.density)
        assertTrue("the QR code is centred: $qr", kotlin.math.abs((qr.left + qr.right) / 2 - w / 2) <= 2)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun landscapeKeepsThemSideBySide() {
        val o = overlay(ThreadJoin.State.NeedsAdmin(now + 60_000, "not an administrator"), Mockup.W, Mockup.H)
        assertFits(o, Mockup.W, Mockup.H)
        val qr = bounds(o, qr(o))
        val text = bounds(o, body(o))
        assertTrue("the QR code $qr left of the text $text", qr.right <= text.left)
    }

    @Test
    @Config(qualifiers = "w320dp-h360dp-port-mdpi")
    fun shortScreenCanScrollToClose() {
        val o = overlay(ThreadJoin.State.NeedsAdmin(now + 60_000, "not an administrator"), 320, 360)
        val scroll = views(o).filterIsInstance<ScrollView>().single()
        val close = views(o).filterIsInstance<TextView>().single { it.text == "Close" }
        val code = bounds(o, qr(o))
        assertTrue("QR code fits before scrolling", code.width() > 0 && Rect(0, 0, 320, 360).contains(code))
        scroll.scrollTo(0, scroll.getChildAt(0).height)
        assertTrue("Close is reachable", Rect(0, 0, 320, 360).contains(bounds(o, close)))
    }

    private fun shots(prefix: String, w: Int, h: Int) {
        Mockup.save("$prefix-1-scan", overlay(ThreadJoin.State.NeedsAdmin(now + 60_000, "not an administrator"), w, h), w, h)
        Mockup.save("$prefix-2-working", overlay(ThreadJoin.State.Working, w, h), w, h)
        Mockup.save("$prefix-3-joined", overlay(ThreadJoin.State.Joined("Example Thread"), w, h), w, h)
        Mockup.save("$prefix-4-failed", overlay(ThreadJoin.State.Failed("home assistant has no preferred thread network"), w, h), w, h)
    }

    @Test
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun portraitMockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        shots("thread-join-portrait", 750, 1334)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun landscapeMockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        shots("thread-join-landscape", Mockup.W, Mockup.H)
    }
}

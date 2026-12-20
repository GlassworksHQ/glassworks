package dev.glassworks.nspanel120

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import android.widget.TextView
import dev.glassworks.nspanel_pro_120.R
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemProperties
import java.util.zip.ZipFile

/** Keep the actual launch drawable and first baked overlay frame in step with the boot zip, even at a different density. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w500dp-h889dp-port-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BootRestTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val frame by lazy { NsPanelApp.frame(app, "px30_evb", "NSPanel120P_3.7.0") }
    private val overlay by lazy { LoadingOverlay(app, frame.bootRest, frame.bootScaleFloor) }

    private fun screen() = Bitmap.createBitmap(750, 1334, Bitmap.Config.ARGB_8888)

    private fun layout() {
        overlay.measure(View.MeasureSpec.makeMeasureSpec(750, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1334, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, 750, 1334)
    }

    // The OS draws the APK launch window before the app can inspect the installed frame.
    // An app-only update must still carry that window into the overlay without a second resize.
    @Test fun olderInstalledFrameKeepsTheAppLaunchAndOverlayTogether() {
        ShadowSystemProperties.override("ro.glassworks.frame.id", "sonoff-nspanel-pro-120")
        ShadowSystemProperties.override("ro.glassworks.frame.version", "0.3.0")
        assertEquals("0.3.0", frame.frameRelease?.stamp)
        checkHandoff()
    }

    @Test fun stockDensityMatchesBoot() = checkHandoff()

    @Test
    @Config(qualifiers = "w600dp-h1067dp-port-200dpi")
    fun overriddenDensityMatchesBoot() = checkHandoff()

    private fun checkHandoff() {
        val expected = screen()
        ZipFile(RepoFiles.file("branding/sonoff-nspanel-pro-120/bootanimation.zip")).use { zip ->
            fun entry(name: String) = zip.getInputStream(zip.getEntry(name))
            val trim = entry("part2/trim.txt").bufferedReader().use { it.readText() }.trim()
            val (x, y) = trim.substringAfter('+').split('+').map { it.toFloat() }
            val part = entry("part2/frame_0000.png").use { BitmapFactory.decodeStream(it) }
            Canvas(expected).apply {
                drawColor(0xff0a0b0f.toInt())
                drawBitmap(part, x, y, null)
            }
        }
        val launch = screen()
        app.getDrawable(R.drawable.launch_backdrop)!!.apply {
            setBounds(0, 0, 750, 1334)
            draw(Canvas(launch))
        }
        assertTrue("launch window", expected.sameAs(launch))
        overlay.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        overlay.previewBoot(0)
        layout()
        val first = screen()
        overlay.draw(Canvas(first))
        assertTrue("first app frame", expected.sameAs(first))
        overlay.previewBoot(LoadingOverlay.BOOT_END_MS)
        layout()
        val word = (0 until overlay.childCount).map { overlay.getChildAt(it) }.filterIsInstance<TextView>()
            .single { it.text == LoadingOverlay.WORDMARK }
        assertEquals(69f, word.textSize, 0f)
    }

    @Test fun deviceAndHostFitAndLongerLinesEllipsize() {
        overlay.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        fun line(): TextView {
            layout()
            return (0 until overlay.childCount).map { overlay.getChildAt(it) }.filterIsInstance<TextView>()
                .single { it.text.toString() == overlay.lineText }
        }
        overlay.previewBoot(0)
        assertEquals(0, line().layout.getEllipsisCount(0))
        overlay.previewBoot(LoadingOverlay.BOOT_END_MS)
        assertEquals(21f, line().textSize, 0f)
        assertEquals(0, line().layout.getEllipsisCount(0))
        val longHost = LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "a".repeat(60) + ".local")
        overlay.show(longHost)
        overlay.fadedOut(longHost)
        assertTrue(line().layout.getEllipsisCount(0) > 0)
    }
}

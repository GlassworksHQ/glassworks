package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Mockup
import java.io.File
import java.time.Duration
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A page change at the panel's size, before and after the loading bar: the S1's card render (Home Assistant's real
 * frontend drawing a made-up home, frames/aqara-s1-plus/design/render.webp) stands in for the page, under the
 * connecting screen (before) or the loading bar (after), laid out as MainActivity lays them out.
 *
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*LoadingBarMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingBarMockups {

    @Before fun interFromSources() = Mockup.interFromSources()

    private fun draw(v: View): Bitmap {
        shadowOf(Looper.getMainLooper()).idle()
        Mockup.layout(v)
        val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        return b
    }

    private fun save(name: String, b: Bitmap) {
        val out = File(Mockup.dir!!, "loading-bar").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun pageChange() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        val render = BitmapFactory.decodeFile(RepoFiles.file("frames/aqara-s1-plus/design/render.webp").path)
        val page = ImageView(a).apply { setImageBitmap(render); scaleType = ImageView.ScaleType.FIT_XY }
        val overlay = LoadingOverlay(a, AqaraS1Plus.BOOT_REST).apply { loadRest = { null } }
        val bar = LoadingBar(a)
        val root = FrameLayout(a).apply {
            addView(page, FrameLayout.LayoutParams(-1, -1))
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
            val h = (LoadingBar.HEIGHT_DP * resources.displayMetrics.density).toInt().coerceAtLeast(2)
            addView(bar, FrameLayout.LayoutParams(-1, h, Gravity.TOP))
        }
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))

        save("0-page", draw(root))

        // Before: every page change covered the page with the connecting screen.
        overlay.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        overlay.previewBoot(LoadingOverlay.BOOT_END_MS)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        overlay.previewPhase(0.3f)
        save("1-before-page-change", draw(root))
        overlay.hide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))

        // After: the page stays, the bar runs along the top edge.
        for ((i, p) in listOf(0.15f, 0.35f, 0.55f, 0.75f, 0.95f).withIndex()) {
            bar.previewAt(p)
            save("2-after-page-change-$i", draw(root))
        }
    }
}

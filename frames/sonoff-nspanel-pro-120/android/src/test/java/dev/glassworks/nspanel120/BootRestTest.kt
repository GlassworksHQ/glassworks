package dev.glassworks.nspanel120

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.view.View
import android.widget.TextView
import dev.glassworks.nspanel_pro_120.R
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.testing.RepoFiles
import java.io.File
import kotlin.math.abs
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

    /**
     * #2664: after the boot frame fades out (BOOT_END_MS), the live "Glassworks" wordmark must match the
     * launch image's baked Inter 200 (opsz 14) wordmark on Android 8.1 (sdk 27) as well as Android 14 (sdk 34).
     */
    @Test
    @Config(sdk = [27, 34])
    fun wordmarkPixelsMatchLaunchImageAfterFade() {
        val launch = screen()
        app.getDrawable(R.drawable.launch_backdrop)!!.apply {
            setBounds(0, 0, 750, 1334)
            draw(Canvas(launch))
        }
        val t0 = System.nanoTime()
        overlay.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        overlay.previewBoot(LoadingOverlay.BOOT_END_MS)
        layout()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val live = screen()
        overlay.draw(Canvas(live))
        val word = (0 until overlay.childCount).map { overlay.getChildAt(it) }.filterIsInstance<TextView>()
            .single { it.text == LoadingOverlay.WORDMARK }
        assertEquals(69f, word.textSize, 0f)

        val bgR = 0x0A; val bgG = 0x0B; val bgB = 0x0F
        fun isInk(p: Int): Boolean =
            abs(Color.red(p) - bgR) > 16 || abs(Color.green(p) - bgG) > 16 || abs(Color.blue(p) - bgB) > 16

        fun inkBounds(b: Bitmap): IntArray {
            var minX = 750; var maxX = -1; var minY = 1334; var maxY = -1; var count = 0
            for (y in word.top until word.bottom) for (x in 0 until 750) {
                if (isInk(b.getPixel(x, y))) {
                    count++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
            return intArrayOf(minX, maxX, minY, maxY, count)
        }

        val lb = inkBounds(launch)
        val ab = inkBounds(live)
        val launchW = lb[1] - lb[0] + 1
        val liveW = ab[1] - ab[0] + 1
        val launchH = lb[3] - lb[2] + 1
        val liveH = ab[3] - ab[2] + 1

        // Best pixel diff within +-2 px so this measures glyph shape/weight, not the known ~1.5 px left / 1 px up
        // centering offset between branding/boot/stack.py (counts trailing tracking) and Android TextView.
        val bgPixel = Color.rgb(bgR, bgG, bgB)
        var bestMeanDiff = Double.POSITIVE_INFINITY
        var bestDx = 0; var bestDy = 0; var bestOver32 = 0; var bestPixels = 1
        for (dy in -2..2) for (dx in -2..2) {
            val uMinX = minOf(lb[0], ab[0] + dx); val uMaxX = maxOf(lb[1], ab[1] + dx)
            val uMinY = minOf(lb[2], ab[2] + dy); val uMaxY = maxOf(lb[3], ab[3] + dy)
            var totalDiff = 0L; var unionPixels = 0; var diffOver32 = 0
            for (y in uMinY..uMaxY) for (x in uMinX..uMaxX) {
                val p = launch.getPixel(x, y)
                val ax = x - dx; val ay = y - dy
                val q = if (ax in 0 until 750 && ay in 0 until 1334) live.getPixel(ax, ay) else bgPixel
                val d = maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
                totalDiff += d; unionPixels++
                if (d > 32) diffOver32++
            }
            val md = totalDiff.toDouble() / unionPixels.coerceAtLeast(1)
            if (md < bestMeanDiff) {
                bestMeanDiff = md; bestDx = dx; bestDy = dy; bestOver32 = diffOver32; bestPixels = unionPixels
            }
        }
        System.err.println(
            "WORDMARK_METRICS sdk=${Build.VERSION.SDK_INT} setupMs=${"%.2f".format(elapsedMs)} " +
                "launch=${lb[0]}..${lb[1]}x${lb[2]}..${lb[3]}(${launchW}x${launchH},ink=${lb[4]}) " +
                "live=${ab[0]}..${ab[1]}x${ab[2]}..${ab[3]}(${liveW}x${liveH},ink=${ab[4]}) " +
                "alignedMeanDiff=${"%.2f".format(bestMeanDiff)}@(dx=$bestDx,dy=$bestDy) " +
                "over32=$bestOver32/$bestPixels(${"%.1f".format(100.0 * bestOver32 / bestPixels)}%)",
        )
        System.getProperty("s1.mockupDir")?.let { dir ->
            val out = File(dir).apply { mkdirs() }
            File(out, "nspanel120-sdk${Build.VERSION.SDK_INT}-launch.png").outputStream().use { launch.compress(Bitmap.CompressFormat.PNG, 100, it) }
            File(out, "nspanel120-sdk${Build.VERSION.SDK_INT}-live.png").outputStream().use { live.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val cropW = 420; val cropX = (750 - cropW) / 2; val cropH = word.height
            val pair = Bitmap.createBitmap(cropW, cropH * 2 + 2, Bitmap.Config.ARGB_8888)
            val c = Canvas(pair)
            c.drawColor(0xFF222630.toInt())
            c.drawBitmap(Bitmap.createBitmap(launch, cropX, word.top, cropW, cropH), 0f, 0f, null)
            c.drawBitmap(Bitmap.createBitmap(live, cropX, word.top, cropW, cropH), 0f, (cropH + 2).toFloat(), null)
            File(out, "nspanel120-sdk${Build.VERSION.SDK_INT}-wordmark-pair.png").outputStream().use { pair.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        // Measured with real Inter 200 (opsz 14) on both sdk=27 and sdk=34: ink box 207..542 x 769..820 (336x52,
        // ink=4023) vs launch 209..543 x 770..821 (335x52, ink=3861); aligned meanDiff=14.67 at (+1,+1).
        // On main without real Inter, sdk=27 renders sans-serif-light: 212..538 x 767..819 (327x53, ink=4739),
        // aligned meanDiff=40.91. Limit 16.5 catches Roboto/weight drift while allowing Skia-vs-Pillow AA noise.
        assertEquals("live ink box matches sdk 27/34 Inter", listOf(207, 542, 769, 820, 4023), ab.toList())
        assertTrue("wordmark width sdk=${Build.VERSION.SDK_INT}: launch=$launchW live=$liveW", abs(liveW - launchW) <= 3)
        assertTrue("wordmark height sdk=${Build.VERSION.SDK_INT}: launch=$launchH live=$liveH", abs(liveH - launchH) <= 2)
        assertTrue("wordmark position sdk=${Build.VERSION.SDK_INT}: launch=${lb[0]}..${lb[1]}x${lb[2]}..${lb[3]} live=${ab[0]}..${ab[1]}x${ab[2]}..${ab[3]}",
            abs(ab[0] - lb[0]) <= 2 && abs(ab[1] - lb[1]) <= 2 && abs(ab[2] - lb[2]) <= 2 && abs(ab[3] - lb[3]) <= 2)
        assertTrue("wordmark aligned pixel diff sdk=${Build.VERSION.SDK_INT}: meanDiff=$bestMeanDiff@(dx=$bestDx,dy=$bestDy)", bestMeanDiff <= 16.5)
    }
}

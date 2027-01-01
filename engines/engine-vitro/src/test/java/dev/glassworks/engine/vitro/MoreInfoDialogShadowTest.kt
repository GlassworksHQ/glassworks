/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.DialogCorners
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.hasLayerUnsafeChild
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dashboardContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The shadow behind every centred More Info dialog (`--ha-box-shadow-l`) and medium popover (`--ha-box-shadow-m`),
 * plus [MoreInfoSheet.dismiss] hardware-layer behavior (#4888).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoDialogShadowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun drawn(alpha: Float): Bitmap {
        val bmp = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val panel = View(activity).apply { layout(100, 100, 300, 300); this.alpha = alpha }
        DialogShadow(dark = false, dp = 1f, radiusPx = 28f).draw(Canvas(bmp), panel)
        return bmp
    }

    /** The pre-#4888 in-place DialogShadow algorithm (INVERSE_WINDING clip + per-layer setShadowLayer). */
    private fun drawLegacy(canvas: Canvas, panel: View, dark: Boolean, dp: Float, radiusPx: Float, medium: Boolean) {
        val layers = when {
            medium && dark -> listOf(DialogShadow.Layer(3f, 6f, -1f, 0.349f), DialogShadow.Layer(8f, 16f, -2f, 0.451f))
            medium -> listOf(DialogShadow.Layer(3f, 6f, -1f, 0.102f), DialogShadow.Layer(8f, 16f, -2f, 0.149f))
            else -> DialogShadow.largeLayers(dark)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, panel.width.toFloat(), panel.height.toFloat())
        val outside = Path().apply {
            addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
            fillType = Path.FillType.INVERSE_WINDING
        }
        canvas.save()
        canvas.translate(panel.left + panel.translationX, panel.top + panel.translationY)
        canvas.scale(panel.scaleX, panel.scaleY, panel.width / 2f, panel.height / 2f)
        canvas.clipPath(outside)
        for (l in layers) {
            val sigma = l.blur / 2f * dp
            val r = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f)
            val a = (l.alpha * panel.alpha * 255).roundToInt().coerceIn(0, 255)
            paint.color = Color.WHITE
            paint.setShadowLayer(r, 0f, l.dy * dp, Color.argb(a, 0, 0, 0))
            val inset = -l.spread * dp
            rect.set(inset, inset, panel.width - inset, panel.height - inset)
            val corner = (radiusPx - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
        paint.clearShadowLayer()
        canvas.restore()
    }

    /** CSS Gaussian tail integral: share of a straight-edge shadow [d] px past its shape edge at standard deviation [sigma]. */
    private fun gaussianPast(d: Double, sigma: Double): Double {
        var sum = 0.0
        val step = sigma / 200.0
        var x = d
        while (x < d + 6.0 * sigma) {
            sum += exp(-0.5 * (x / sigma) * (x / sigma)) * step
            x += step
        }
        return sum / (sigma * Math.sqrt(2.0 * Math.PI))
    }

    /** Combined CSS black alpha at [d] px below the bottom edge (along the horizontal middle of a wide box). */
    private fun cssBottomAlpha(d: Double, dark: Boolean, dp: Double, medium: Boolean): Double {
        val layers = when {
            medium && dark -> listOf(DialogShadow.Layer(3f, 6f, -1f, 0.349f), DialogShadow.Layer(8f, 16f, -2f, 0.451f))
            medium -> listOf(DialogShadow.Layer(3f, 6f, -1f, 0.102f), DialogShadow.Layer(8f, 16f, -2f, 0.149f))
            else -> DialogShadow.largeLayers(dark)
        }
        // SRC_OVER composition of two black shadows (commutative).
        var alpha = 0.0
        for (l in layers) {
            val sigma = l.blur * dp / 2.0
            val edge = (l.dy + l.spread) * dp
            val layerA = l.alpha * gaussianPast(d + 0.5 - edge, sigma)
            alpha = alpha + layerA * (1.0 - alpha)
        }
        return alpha
    }

    @Test
    fun aDialogFadingInFromNothingCastsNothing() {
        val bmp = drawn(0f)
        assertEquals(0, Color.alpha(bmp.getPixel(200, 200)))
        assertEquals(0, Color.alpha(bmp.getPixel(200, 310)))
    }

    @Test
    fun theShadowFallsAroundTheDialogAndNeverUnderIt() {
        val bmp = drawn(1f)
        assertEquals("nothing under the dialog, which fades over it", 0, Color.alpha(bmp.getPixel(200, 200)))
        assertTrue("the shadow under the dialog's bottom edge", Color.alpha(bmp.getPixel(200, 310)) > 0)
    }

    /**
     * At rest, compare the cached DialogShadow against both the legacy per-frame blur and HA's analytic CSS Gaussian
     * across 1, 1.33, 1.5, 2, 2.625, light and dark, large and medium, HistoryZoom's 48 dp pill, and HaToast's 4 dp toast.
     */
    @Test
    fun cachedPictureMatchesCssAndLegacyAcrossDensitiesAndShapes() {
        data class Shape(val name: String, val wDp: Float, val hDp: Float, val rDp: Float, val medium: Boolean)
        val shapes = listOf(
            Shape("large-dialog", 320f, 260f, 28f, medium = false),
            Shape("medium-popover", 240f, 180f, 8f, medium = true),
            Shape("history-zoom-button", 120f, 48f, 24f, medium = false),
            Shape("toast", 260f, 48f, 4f, medium = false),
        )
        val report = StringBuilder()
        var worstCss = 0.0
        var worstLegacy = 0
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            for (dark in listOf(false, true)) {
                for (s in shapes) {
                    BoxShadows.tiles.clear()
                    val pad = (65f * dp).roundToInt()
                    val w = (s.wDp * dp).roundToInt()
                    val h = (s.hDp * dp).roundToInt()
                    val r = s.rDp * dp
                    val bmpW = w + 2 * pad
                    val bmpH = h + 2 * pad
                    val panel = View(activity).apply { layout(pad, pad, pad + w, pad + h) }
                    val cached = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    val legacy = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    DialogShadow(dark, dp, r, medium = s.medium).draw(Canvas(cached), panel)
                    drawLegacy(Canvas(legacy), panel, dark, dp, r, s.medium)

                    // Nothing drawn inside the dialog's center.
                    assertEquals("${s.name} dp=$dp dark=$dark center", 0, Color.alpha(cached.getPixel(pad + w / 2, pad + h / 2)))

                    var maxDiffLegacy = 0
                    for (y in 0 until bmpH step 2) {
                        for (x in 0 until bmpW step 2) {
                            if (atRoundEdge(x, y, RectF(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat()), r)) continue
                            val d = abs(Color.alpha(cached.getPixel(x, y)) - Color.alpha(legacy.getPixel(x, y)))
                            if (d > maxDiffLegacy) maxDiffLegacy = d
                        }
                    }
                    if (maxDiffLegacy > worstLegacy) worstLegacy = maxDiffLegacy

                    // Along the bottom straight edge (wide shapes only so corners don't overlap the centerline):
                    // compare against HA's true CSS Gaussian (the kept picture has the browser's blur).
                    var maxDiffCss = 0.0
                    var maxLegacyCss = 0.0
                    if (s.wDp >= 240f && s.hDp >= 180f) {
                        val cx = pad + w / 2
                        val maxDist = ((if (s.medium) 24f else 48f) * dp).roundToInt()
                        for (dist in 0..maxDist) {
                            val want = cssBottomAlpha(dist.toDouble(), dark, dp.toDouble(), s.medium)
                            val gotNew = Color.alpha(cached.getPixel(cx, pad + h + dist)) / 255.0
                            val gotOld = Color.alpha(legacy.getPixel(cx, pad + h + dist)) / 255.0
                            maxDiffCss = maxOf(maxDiffCss, abs(gotNew - want))
                            maxLegacyCss = maxOf(maxLegacyCss, abs(gotOld - want))
                        }
                        if (maxDiffCss > worstCss) worstCss = maxDiffCss
                        assertTrue(
                            "${s.name} dp=$dp dark=$dark CSS diff=%.4f (legacy=%.4f)".format(maxDiffCss, maxLegacyCss),
                            maxDiffCss <= 0.025,
                        )
                    }
                    // Legacy uses un-corrected Skia software box blur (up to ~9% width error on software canvases);
                    // cached BoxShadows has the browser's blur (GaussShadow), so diff vs legacy stays small.
                    assertTrue(
                        "${s.name} dp=$dp dark=$dark diff vs legacy=$maxDiffLegacy/255",
                        maxDiffLegacy <= 12,
                    )
                    report.append("${s.name} dp=$dp dark=$dark legacyDiff=$maxDiffLegacy/255 cssDiff=${"%.4f".format(maxDiffCss)} legacyCss=${"%.4f".format(maxLegacyCss)}\n")
                }
            }
        }
        println("DialogShadow pixel comparison (worstLegacy=$worstLegacy/255, worstCss=${"%.4f".format(worstCss)}):\n$report")
    }

    /** Scaling 0.94 -> 1.0 filters mid-animation copies, uses no extra tiles, and lands on 1.0 with zero jump. */
    @Test
    fun scalingFiltersMidAnimationAndLandsWithoutJump() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = true, dp = 1.5f, radiusPx = 42f)
        val panel = View(activity).apply { layout(120, 120, 520, 480) }
        val filteredFlags = ArrayList<Boolean>()
        var clipPaths = 0
        var saveLayers = 0
        val bmp = Bitmap.createBitmap(700, 660, Bitmap.Config.ARGB_8888)
        val recording = object : Canvas(bmp) {
            override fun clipPath(path: Path): Boolean { clipPaths++; return super.clipPath(path) }
            override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int {
                saveLayers++; return super.saveLayerAlpha(l, t, r, b, alpha)
            }
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
                filteredFlags += (paint?.isFilterBitmap == true)
                super.drawBitmap(bitmap, src, dst, paint)
            }
        }

        val before = BoxShadows.made
        for (scale in listOf(0.94f, 0.97f, 0.995f)) {
            filteredFlags.clear()
            panel.scaleX = scale
            panel.scaleY = scale
            panel.alpha = (scale - 0.94f) / 0.06f + 0.1f
            shadow.draw(recording, panel)
            assertTrue("scale=$scale draws cached tiles", filteredFlags.isNotEmpty())
            assertTrue("scale=$scale enables bitmap filtering", filteredFlags.all { it })
        }
        assertEquals("one tile built across the whole scale animation", 1, BoxShadows.made - before)
        assertEquals("no clipPath on canvas", 0, clipPaths)
        assertEquals("no saveLayerAlpha during fade+scale", 0, saveLayers)

        // At rest (1.0), filtering turns off and produces the exact same pixels as filtered 1.0 (no jump at end).
        filteredFlags.clear()
        panel.scaleX = 1f
        panel.scaleY = 1f
        panel.alpha = 1f
        bmp.eraseColor(Color.TRANSPARENT)
        shadow.draw(recording, panel)
        assertTrue("at rest 1.0 is unfiltered", filteredFlags.isNotEmpty() && filteredFlags.none { it })
        assertEquals("still one tile", 1, BoxShadows.made - before)

        val filteredAtOne = Bitmap.createBitmap(700, 660, Bitmap.Config.ARGB_8888)
        val unfilteredAtOne = Bitmap.createBitmap(700, 660, Bitmap.Config.ARGB_8888)
        val direct = BoxShadows(
            DialogShadow.largeLayers(dark = true).map { l ->
                BoxShadow(0f, l.dy, l.blur, l.spread, Color.argb((l.alpha * 255).roundToInt(), 0, 0, 0))
            },
            dp = 1.5f, radiusPx = 42f, keep = true,
        )
        direct.draw(Canvas(filteredAtOne), RectF(120f, 120f, 520f, 480f), FloatArray(8) { 42f }, filter = true)
        direct.draw(Canvas(unfilteredAtOne), RectF(120f, 120f, 520f, 480f), FloatArray(8) { 42f }, filter = false)
        assertTrue("no pixel jump when filter switches off at scale=1.0", filteredAtOne.sameAs(unfilteredAtOne))

        // Near-end frame (0.995) vs rest (1.0): smooth transition along the bottom shadow, no sudden discontinuity.
        val nearEnd = Bitmap.createBitmap(700, 660, Bitmap.Config.ARGB_8888)
        panel.scaleX = 0.995f
        panel.scaleY = 0.995f
        panel.alpha = 1f
        shadow.draw(Canvas(nearEnd), panel)
        val maxNearEndStep = (485..540).maxOf { y ->
            abs(Color.alpha(nearEnd.getPixel(320, y)) - Color.alpha(unfilteredAtOne.getPixel(320, y)))
        }
        assertTrue("smooth landing from 0.995 to 1.0 (max diff=$maxNearEndStep)", maxNearEndStep <= 6)
    }

    /** A dialog growing while open stretches the same cached tile with zero rebuilds once tall enough, and updates cleanly below that. */
    @Test
    fun heightChangesWhileOpenReuseTileWithoutBlurringPerFrame() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = false, dp = 1.5f, radiusPx = 42f)
        val panel = View(activity)
        val bmp = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
        val before = BoxShadows.made
        // Large dialog heights >= 2 * corner + 1 (= 261 px at 1.5x): zero rebuilds as content loads.
        for (h in listOf(300, 420, 600)) {
            panel.layout(100, 100, 460, 100 + h)
            bmp.eraseColor(Color.TRANSPARENT)
            shadow.draw(Canvas(bmp), panel)
            assertTrue("shadow follows bottom edge at h=$h", Color.alpha(bmp.getPixel(280, 100 + h + 10)) > 0)
            assertEquals("interior stays clear at h=$h", 0, Color.alpha(bmp.getPixel(280, 100 + h / 2)))
        }
        assertEquals("growing large dialog reuses one tile", 1, BoxShadows.made - before)

        // Short box below 2 * corner + 1: caches each height cleanly without falling back to settle-wait blurring.
        val shortBefore = BoxShadows.made
        panel.layout(100, 100, 460, 100 + 60)
        repeat(4) { shadow.draw(Canvas(bmp), panel) }
        assertEquals("short height builds once and reuses", shortBefore + 1, BoxShadows.made)
    }

    /** Fractional left/top/translation copies the cached tile with filtering instead of falling back to live blur. */
    @Test
    fun fractionalTranslationCopiesCachedTileWithFiltering() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = true, dp = 1.5f, radiusPx = 42f)
        val panel = View(activity).apply {
            layout(120, 120, 480, 420)
            translationX = 0.4f
            translationY = 12.6f
        }
        var clipPaths = 0
        var drawPaths = 0
        val filtered = ArrayList<Boolean>()
        val bmp = Bitmap.createBitmap(660, 620, Bitmap.Config.ARGB_8888)
        val canvas = object : Canvas(bmp) {
            override fun clipPath(path: Path): Boolean { clipPaths++; return super.clipPath(path) }
            override fun drawPath(path: Path, paint: Paint) { drawPaths++; super.drawPath(path, paint) }
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
                filtered += (paint?.isFilterBitmap == true)
                super.drawBitmap(bitmap, src, dst, paint)
            }
        }
        val before = BoxShadows.made
        repeat(5) { shadow.draw(canvas, panel) }
        assertEquals("tile built once for fractional translation", 1, BoxShadows.made - before)
        assertEquals("no per-frame clipPath", 0, clipPaths)
        assertEquals("no per-frame blur drawPath", 0, drawPaths)
        assertTrue("fractional copy enables filtering", filtered.isNotEmpty() && filtered.all { it })
        assertTrue("shadow shifted down with translationY", Color.alpha(bmp.getPixel(300, 440)) > 0)
    }

    /**
     * With MOST_TOGETHER full of active card tiles at 1.5x and 2x dark theme, AND with MOST_BYTES exceeded at 2.625x
     * dark theme, DialogShadow still caches its tile (never blurs per frame) and takes no saveLayerAlpha when alpha < 1.
     */
    @Test
    fun fullTileCacheAndOversizedDensityNeverFallBackToPerFrameBlurOrSaveLayer() {
        val prevLimit = BoxShadows.mostTogether
        try {
            for (dp in listOf(1.5f, 2f, 2.625f)) {
                BoxShadows.tiles.clear()
                // Fill MOST_TOGETHER with freshly drawn card tiles so roomFor() cannot evict them.
                BoxShadows.mostTogether = 200 * 1024L
                val filler = List(5) { idx ->
                    BoxShadows(BoxShadows.parse("0 14px 38px rgba(0,0,0,0.45)", Color.BLACK)!!, 1f, 18f).also { b ->
                        val tmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
                        b.draw(Canvas(tmp), RectF(80f, 80f, 320f, 140f + idx * 8f), FloatArray(8) { 18f })
                    }
                }
                assertTrue("filler kept alive", filler.isNotEmpty())

                val shadow = DialogShadow(dark = true, dp = dp, radiusPx = 28f * dp)
                val w = (320f * dp).roundToInt()
                val h = (260f * dp).roundToInt()
                val pad = (65f * dp).roundToInt()
                val panel = View(activity).apply {
                    layout(pad, pad, pad + w, pad + h)
                    alpha = 0.5f
                }
                var saveLayers = 0
                var drawPaths = 0
                var clipPaths = 0
                val bmp = Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888)
                val canvas = object : Canvas(bmp) {
                    override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int {
                        saveLayers++; return super.saveLayerAlpha(l, t, r, b, alpha)
                    }
                    override fun drawPath(path: Path, paint: Paint) { drawPaths++; super.drawPath(path, paint) }
                    override fun clipPath(path: Path): Boolean { clipPaths++; return super.clipPath(path) }
                }
                val before = BoxShadows.made
                repeat(6) { shadow.draw(canvas, panel) }
                assertEquals("dp=$dp builds 1 tile across 6 frames", 1, BoxShadows.made - before)
                assertEquals("dp=$dp alpha<1 takes no saveLayerAlpha", 0, saveLayers)
                assertEquals("dp=$dp takes no live blur drawPath", 0, drawPaths)
                if (dp <= 2f) {
                    assertEquals("dp=$dp fits in one 1x tile with zero clipPath", 0, clipPaths)
                }
                assertTrue("dp=$dp draws visible shadow", Color.alpha(bmp.getPixel(pad + w / 2, pad + h + (12f * dp).roundToInt())) > 0)
                assertEquals("dp=$dp interior stays clear", 0, Color.alpha(bmp.getPixel(pad + w / 2, pad + h / 2)))
            }
        } finally {
            BoxShadows.mostTogether = prevLimit
            BoxShadows.tiles.clear()
        }
    }

    /** Different DialogShadow instances with the same theme/density/radius share one cached tile key. */
    @Test
    fun separateDialogInstancesShareOneTile() {
        BoxShadows.tiles.clear()
        val a = DialogShadow(dark = true, dp = 2f, radiusPx = 56f)
        val b = DialogShadow(dark = true, dp = 2f, radiusPx = 56f)
        val panelA = View(activity).apply { layout(150, 150, 750, 650) }
        val panelB = View(activity).apply { layout(150, 150, 820, 720) }
        val bmp = Bitmap.createBitmap(1000, 900, Bitmap.Config.ARGB_8888)
        val before = BoxShadows.made
        a.draw(Canvas(bmp), panelA)
        b.draw(Canvas(bmp), panelB)
        assertEquals("two dialogs of different sizes share one tile", 1, BoxShadows.made - before)
    }

    /** Below Android 9 (API 23), hardware canvases skip DialogShadow unchanged while software canvases still draw. */
    @Test
    @Config(sdk = [23])
    fun api23SkipsHardwareCanvasAndDrawsOnSoftwareCanvas() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = false, dp = 1f, radiusPx = 28f)
        val panel = View(activity).apply { layout(100, 100, 300, 300) }
        var hwDraws = 0
        val hwCanvas = object : Canvas() {
            override fun isHardwareAccelerated() = true
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) { hwDraws++ }
            override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) { hwDraws++ }
            override fun drawPath(path: Path, paint: Paint) { hwDraws++ }
            override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int { hwDraws++; return 0 }
        }
        val before = BoxShadows.made
        shadow.draw(hwCanvas, panel)
        assertEquals("API 23 hardware canvas draws nothing", 0, hwDraws)
        assertEquals("API 23 hardware canvas allocates no tile", 0, BoxShadows.made - before)

        // Robolectric SDK 23 uses legacy stub bitmaps (no rasterized pixels), so verify draw operations on software Canvas.
        var swBitmapDraws = 0
        var swPathDraws = 0
        val swCanvas = object : Canvas(Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)) {
            override fun isHardwareAccelerated() = false
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
                swBitmapDraws++; super.drawBitmap(bitmap, src, dst, paint)
            }
            override fun drawPath(path: Path, paint: Paint) {
                swPathDraws++; super.drawPath(path, paint)
            }
        }
        shadow.draw(swCanvas, panel)
        assertEquals("API 23 software canvas builds 1 tile", 1, BoxShadows.made - before)
        assertTrue("API 23 software canvas copies cached tile", swBitmapDraws >= 8)
        assertEquals("API 23 software canvas does not live-blur path", 0, swPathDraws)
    }

    /** Pre-API 28 with native Skia (API 26): hardware canvas still skips while software canvas renders real shadow pixels. */
    @Test
    @Config(sdk = [26])
    fun api26SkipsHardwareCanvasAndRendersPixelsOnSoftwareCanvas() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = false, dp = 1f, radiusPx = 28f)
        val panel = View(activity).apply { layout(100, 100, 300, 300) }
        var hwDraws = 0
        val hwCanvas = object : Canvas() {
            override fun isHardwareAccelerated() = true
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) { hwDraws++ }
            override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) { hwDraws++ }
            override fun drawPath(path: Path, paint: Paint) { hwDraws++ }
        }
        val before = BoxShadows.made
        shadow.draw(hwCanvas, panel)
        assertEquals("API 26 hardware canvas draws nothing", 0, hwDraws)
        assertEquals("API 26 hardware canvas allocates no tile", 0, BoxShadows.made - before)

        val swBmp = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        shadow.draw(Canvas(swBmp), panel)
        assertTrue("API 26 software canvas renders visible shadow", Color.alpha(swBmp.getPixel(200, 310)) > 0)
        assertEquals("API 26 software canvas interior stays clear", 0, Color.alpha(swBmp.getPixel(200, 200)))
    }

    /** On API 34 hardware canvas, DialogShadow copies its cached tile with zero live blur or clipPath. */
    @Test
    fun api34HardwareCanvasCopiesCachedTile() {
        BoxShadows.tiles.clear()
        val shadow = DialogShadow(dark = false, dp = 1.5f, radiusPx = 42f)
        val panel = View(activity).apply { layout(100, 100, 460, 420); alpha = 0.7f }
        var bitmapDraws = 0
        var pathDraws = 0
        var clipPaths = 0
        var saveLayers = 0
        val hwCanvas = object : Canvas(Bitmap.createBitmap(600, 560, Bitmap.Config.ARGB_8888)) {
            override fun isHardwareAccelerated() = true
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) { bitmapDraws++ }
            override fun drawPath(path: Path, paint: Paint) { pathDraws++ }
            override fun clipPath(path: Path): Boolean { clipPaths++; return true }
            override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int { saveLayers++; return 0 }
        }
        val before = BoxShadows.made
        repeat(4) { shadow.draw(hwCanvas, panel) }
        assertEquals("one tile made", 1, BoxShadows.made - before)
        assertTrue("draws via cached bitmap copies", bitmapDraws >= 8 * 4)
        assertEquals("no live blur path", 0, pathDraws)
        assertEquals("no clipPath", 0, clipPaths)
        assertEquals("no saveLayerAlpha", 0, saveLayers)
    }

    /**
     * MoreInfoSheet.dismiss() animates with a hardware layer for ordinary dialogs, and skips withLayer() when the
     * panel holds a direct surface (SurfaceView, TextureView, or WebView) so it keeps drawing without a black frame.
     */
    @Test
    fun moreInfoSheetDismissUsesLayerUnlessPanelHoldsDirectSurfaceOrWebView() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            val store = EntityStore().apply {
                putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            }
            fun openSheet(extraChild: View? = null): Pair<MoreInfoSheet, ViewGroup> {
                val ctx = testContext(activity, store)
                val sheet = MoreInfoSheet(ctx) {}
                (activity.window.decorView as ViewGroup).addView(sheet)
                sheet.show("light.desk")
                sheet.measure(
                    View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                )
                sheet.layout(0, 0, 1024, 720)
                // Finish enter animation frame-by-frame.
                repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
                val panel = sheet.surface as ViewGroup
                if (extraChild != null) panel.addView(extraChild)
                return sheet to panel
            }

            // Ordinary dialog: dismiss promotes panel to a transient hardware layer while animating, then clears it.
            val (plainSheet, plainPanel) = openSheet()
            assertFalse("plain dialog has no layer-unsafe child", hasLayerUnsafeChild(plainPanel))
            plainSheet.dismiss()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            assertEquals("plain dismiss promotes panel to hardware layer", View.LAYER_TYPE_HARDWARE, plainPanel.layerType)
            repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
            assertEquals("layer cleared when exit completes", View.LAYER_TYPE_NONE, plainPanel.layerType)

            // Direct surfaces (live camera TextureView, SurfaceView, WebView): skip withLayer() so nothing black-frames.
            for (unsafe in listOf<View>(
                TextureView(activity),
                SurfaceView(activity),
                FrameLayout(activity).apply { addView(WebView(activity)) },
            )) {
                val (sheet, panel) = openSheet(unsafe)
                assertTrue("${unsafe.javaClass.simpleName} detected as layer-unsafe", hasLayerUnsafeChild(panel))
                sheet.dismiss()
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                assertEquals(
                    "${unsafe.javaClass.simpleName} must not be wrapped in hardware layer during dismiss",
                    View.LAYER_TYPE_NONE,
                    panel.layerType,
                )
                repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
            }
        } finally {
            ShadowChoreographer.setPaused(false)
        }
    }

    /** Pre-warming before a dialog opens builds the shared tile once so frame 1 of opening only copies it. */
    @Test
    fun prewarmBuildsTileBeforeOpeningStarts() {
        for (dp in listOf(1.5f, 2f, 2.625f)) {
            BoxShadows.tiles.clear()
            val before = BoxShadows.made
            DialogShadow.prewarm(dark = true, dp = dp, radiusPx = 28f * dp)
            assertEquals("dp=$dp prewarm builds 1 tile", 1, BoxShadows.made - before)
            DialogShadow.prewarm(dark = true, dp = dp, radiusPx = 28f * dp)
            assertEquals("dp=$dp repeat prewarm is a no-op", 1, BoxShadows.made - before)

            val dialog = DialogShadow(dark = true, dp = dp, radiusPx = 28f * dp)
            val w = (360f * dp).roundToInt()
            val h = (280f * dp).roundToInt()
            val pad = (65f * dp).roundToInt()
            val panel = View(activity).apply { layout(pad, pad, pad + w, pad + h) }
            dialog.draw(Canvas(Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888)), panel)
            assertEquals("dp=$dp opening dialog reuses prewarmed tile with zero extra blurs", 1, BoxShadows.made - before)
        }
    }

    /** Below API 28, prewarm is a no-op because hardware canvases skip DialogShadow. */
    @Test
    @Config(sdk = [23])
    fun api23PrewarmIsNoOp() {
        BoxShadows.tiles.clear()
        val before = BoxShadows.made
        DialogShadow.prewarm(dark = true, dp = 1.5f, radiusPx = 42f)
        assertEquals("API 23 prewarm allocates nothing", 0, BoxShadows.made - before)
    }

    /** With dashboard zoom active, VitroView's idle prewarm uses the dialogs' zoomed ctx.dp so opening More Info hits the warmed tile. */
    @Test
    fun prewarmUnderDashboardZoomMatchesDialogDp() {
        val zoomedCtx = dashboardContext(activity, EngineSettings(emptyList(), zoom = 1.5f, remoteDebugging = false))
        try {
            BoxShadows.tiles.clear()
            val store = EntityStore().apply {
                putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 180)))
            }
            val vitro = VitroView(zoomedCtx, store, Color.WHITE).apply { useTestSession() }
            (activity.window.decorView as ViewGroup).addView(vitro, ViewGroup.LayoutParams(960, 600))
            val cfg = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[{"type":"tile","entity":"light.desk"}]}]}"""))
            vitro.setDashboard(cfg, initialViewPath = null)
            vitro.measure(
                View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            )
            vitro.layout(0, 0, 960, 600)
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)

            val dialogDp = vitro.cardContext(vitro.headerTheme(), viewIndex = -1)!!.dp
            assertTrue("zoomed dialog dp differs from unzoomed activity density", dialogDp != activity.resources.displayMetrics.density)
            val beforeOpen = BoxShadows.made
            vitro.openMoreInfo("light.desk")
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
            val sheet = vitro.openSheet!!
            sheet.measure(
                View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            )
            sheet.layout(0, 0, 960, 600)
            sheet.surface.alpha = 1f
            sheet.draw(Canvas(Bitmap.createBitmap(960, 600, Bitmap.Config.ARGB_8888)))
            assertEquals("opening More Info under zoom reuses the prewarmed tile", 0, BoxShadows.made - beforeOpen)
        } finally {
            dashboardContext(activity, EngineSettings(emptyList(), zoom = 0f, remoteDebugging = false))
        }
    }

    /** Optionally writes before/after open-dialog PNGs (light & dark) when -PvitroMockupDir=<dir> is set. */
    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h640dp-hdpi")
    fun openDialogBeforeAfterSnapshots() {
        val dir = System.getProperty("vitro.mockupDir")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        dir.mkdirs()
        val wideActivity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk Lamp", "brightness" to 180, "supported_color_modes" to listOf("color_temp", "rgb"))))
        }
        val w = 1440
        val h = 960
        for (dark in listOf(false, true)) {
            val theme = ThemeResolver.resolve(ThemeCatalog(), dark)
            val ctx = testContext(wideActivity, store, theme = theme)
            val sheet = MoreInfoSheet(ctx) {}
            (wideActivity.window.decorView as ViewGroup).addView(sheet)
            sheet.show("light.desk")
            sheet.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            sheet.layout(0, 0, w, h)
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
            sheet.surface.alpha = 1f
            sheet.surface.scaleX = 1f
            sheet.surface.scaleY = 1f
            sheet.surface.translationY = 0f
            val bg = if (dark) 0xFF282828.toInt() else 0xFFF5F5F5.toInt()
            val label = if (dark) "dark" else "light"

            // After (cached BoxShadows DialogShadow)
            val after = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            sheet.draw(Canvas(after))
            FileOutputStream(File(dir, "after-$label.png")).use { after.compress(Bitmap.CompressFormat.PNG, 100, it) }

            // Before (legacy in-place DialogShadow + dialog surface/scrim)
            val before = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            val c = Canvas(before)
            sheet.background?.let { it.setBounds(0, 0, w, h); it.draw(c) }
            drawLegacy(c, sheet.surface, dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp, medium = false)
            c.save()
            c.translate(sheet.surface.left.toFloat(), sheet.surface.top.toFloat())
            sheet.surface.draw(c)
            c.restore()
            FileOutputStream(File(dir, "before-$label.png")).use { before.compress(Bitmap.CompressFormat.PNG, 100, it) }
            (wideActivity.window.decorView as ViewGroup).removeView(sheet)
        }
    }

    /** Logs More Info first-frame phase timings (construct, show/build, measure+layout, cold vs warm shadow tile, first draw). */
    @Test
    fun firstFrameBreakdownTimings() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 180, "supported_color_modes" to listOf("color_temp", "rgb"))))
        }
        val ctx = testContext(activity, store)
        val bmp = Bitmap.createBitmap(1024, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Warm classloading once, then time a fresh sheet.
        MoreInfoSheet(ctx) {}.apply { show("light.desk") }
        BoxShadows.tiles.clear()

        val t0 = System.nanoTime()
        val sheet = MoreInfoSheet(ctx) {}
        val t1 = System.nanoTime()
        sheet.show("light.desk")
        val t2 = System.nanoTime()
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        sheet.layout(0, 0, 1024, 720)
        val t3 = System.nanoTime()
        sheet.surface.alpha = 1f
        sheet.draw(canvas)
        val t4 = System.nanoTime()
        sheet.draw(canvas)
        val t5 = System.nanoTime()

        val tileTimings = StringBuilder()
        for (dp in listOf(1f, 1.5f, 2f, 2.625f)) {
            BoxShadows.tiles.clear()
            val s = DialogShadow(dark = true, dp = dp, radiusPx = 28f * dp)
            val w = (400f * dp).roundToInt()
            val h = (320f * dp).roundToInt()
            val pad = (65f * dp).roundToInt()
            val p = View(activity).apply { layout(pad, pad, pad + w, pad + h) }
            val c = Canvas(Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888))
            val a = System.nanoTime()
            s.draw(c, p)
            val b = System.nanoTime()
            s.draw(c, p)
            val d = System.nanoTime()
            tileTimings.append(" dp=$dp:cold=%.2fms/warm=%.2fms".format((b - a) / 1e6, (d - b) / 1e6))
        }
        println(
            "MoreInfo first-frame (host CPU): construct=%.2fms show=%.2fms measure+layout=%.2fms drawCold=%.2fms drawWarm=%.2fms | tiles:%s"
                .format((t1 - t0) / 1e6, (t2 - t1) / 1e6, (t3 - t2) / 1e6, (t4 - t3) / 1e6, (t5 - t4) / 1e6, tileTimings)
        )
        assertTrue(t5 > t0)
    }
}

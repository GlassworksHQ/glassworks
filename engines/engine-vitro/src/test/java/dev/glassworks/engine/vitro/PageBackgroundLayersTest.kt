/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.SvgFallback
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Multi-layer page backgrounds mixing pictures and gradients (#4424) and scrolling non-fixed gradients (#4423).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageBackgroundLayersTest {
    private var server: HttpServer? = null
    private val realGlassWorker = CardGlass.worker

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        CardGlass.worker = realGlassWorker
        VitroImageCache.clear()
        SvgFallback.clear()
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun pngBytes(w: Int, h: Int, paint: (Int, Int) -> Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bmp.setPixel(x, y, paint(x, y))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun startServer(files: Map<String, ByteArray>): Pair<String, AtomicInteger> {
        val hits = AtomicInteger(0)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for ((path, bytes) in files) {
                createContext(path) { ex ->
                    hits.incrementAndGet()
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
            start()
        }
        server = srv
        return "http://127.0.0.1:${srv.address.port}" to hits
    }

    private fun drainMain(until: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!until() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!until()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setupView(
        activity: Activity,
        haBase: String,
        themesJson: String,
        cardsJson: String,
        w: Int = 960,
        h: Int = 480,
    ): VitroView {
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = haBase)
            holdFirstBuildForStatesMs = 0
        }
        vv.setThemes(ThemeCatalog.parse(JSONObject(themesJson)))
        val dash = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"title":"One","path":"one","cards":$cardsJson}]}"""),
        )
        vv.setDashboard(dash, "one")
        vv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        return vv
    }

    private fun drawView(vv: VitroView): Bitmap =
        Bitmap.createBitmap(vv.width, vv.height, Bitmap.Config.ARGB_8888).also { vv.draw(Canvas(it)) }

    @Test
    fun pictureAndGradientParseIntoOrderedLayers() {
        val spec = "url('/local/wave.png') center / cover no-repeat, radial-gradient(circle at 20% 10%, #2a1e47, transparent 60%), #0e0b16"
        val parsed = ThemeResolver.parseBackground(spec, 0xFF111111.toInt())
        assertTrue("mixed picture + gradient must parse as Layers, not ImageUrl ($parsed)", parsed is ThemeBackground.Layers)
        val layers = (parsed as ThemeBackground.Layers).css
        assertEquals(2, layers.layers.size)
        assertEquals(0xFF0E0B16.toInt(), layers.color)

        // Repeating / conic gradients beside valid picture + gradient are dropped individually, keeping the valid layers.
        val withConic = "conic-gradient(#fff, #000), url('/local/p.png') 0 0 / 28px 48px repeat, linear-gradient(180deg, #102030, #405060)"
        val parsedConic = ThemeResolver.parseBackground(withConic, 0) as ThemeBackground.Layers
        assertEquals(2, parsedConic.css.layers.size)
    }

    @Test
    fun haPanelBackgroundUsedBetweenLovelaceAndPrimary() {
        val catalog = ThemeCatalog.parse(
            JSONObject(
                """{"themes":{"p":{"ha-panel-background":"linear-gradient(180deg, #ff0000, #0000ff)","primary-background-color":"#111111"}}}""",
            ),
        )
        val resolved = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "p")
        assertTrue("ha-panel-background should resolve when lovelace-background is absent (${resolved.background})", resolved.background is ThemeBackground.LinearGradient)
    }

    @Test
    fun nonFixedGradientScrollsOnScrollTargetAndStretchesToTallPage() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val tallLines = (1..40).joinToString("\\n\\n") { "Tall line $it" }
            val vv = setupView(
                controller.get(),
                "http://192.0.2.1:8123",
                """{"default_theme":"G","default_dark_theme":"G","themes":{"G":{"lovelace-background":"linear-gradient(180deg, #ff0000 0%, #00ff00 50%, #0000ff 100%)"}}}""",
                """[{"type":"markdown","content":"$tallLines"}]""",
                w = 600,
                h = 400,
            )
            val scroll = vv.viewCache[0] as ScrollView
            val content = scroll.getChildAt(0)
            assertTrue("content must be taller than viewport (${content.height} > ${vv.height})", content.height > vv.height)
            assertTrue("non-fixed gradient paints on scroll content", content.background is CssBackgroundDrawable)
            assertEquals("fixed backdrop stays hidden", View.GONE, vv.backdrop.visibility)
            assertEquals("fixed backdrop stays unlayered", View.LAYER_TYPE_NONE, vv.backdrop.layerType)

            // Bottom of first screen is mid-page (still red/green, not pure blue as viewport-fixed would be).
            val shot = drawView(vv)
            val bot = shot.getPixel(4, vv.height - 4)
            assertTrue("bottom of first screen on tall page should not be blue (${Integer.toHexString(bot)})", Color.blue(bot) < 40)
            assertTrue("bottom of first screen should have green transition (${Integer.toHexString(bot)})", Color.green(bot) > 40)

            // Content growing after first draw updates the scrolling gradient's bounds and stretches it on next draw.
            val beforeH = content.height
            val column = (content as LinearLayout).getChildAt(0) as LinearLayout
            column.addView(View(controller.get()), LinearLayout.LayoutParams(10, 600))
            vv.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 600, 400)
            val grownShot = drawView(vv)
            assertTrue("content grew after first draw ($beforeH -> ${content.height})", content.height >= beforeH + 500)
            assertEquals("drawable bounds track grown content height", content.height, content.background.bounds.height())
            assertTrue("stretched gradient is redder at bottom of screen 1", Color.red(grownShot.getPixel(4, vv.height - 4)) > Color.red(bot))
        }
    }

    @Test
    fun fixedGradientStaysOnHardwareBackdropAtViewportHeight() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val tallLines = (1..40).joinToString("\\n\\n") { "Tall line $it" }
            val vv = setupView(
                controller.get(),
                "http://192.0.2.1:8123",
                """{"default_theme":"F","default_dark_theme":"F","themes":{"F":{"lovelace-background":"linear-gradient(180deg, #ff0000 0%, #00ff00 50%, #0000ff 100%) fixed"}}}""",
                """[{"type":"markdown","content":"$tallLines"}]""",
                w = 600,
                h = 400,
            )
            val content = (vv.viewCache[0] as ScrollView).getChildAt(0)
            assertNull("fixed gradient leaves scroll content clear", content.background)
            assertTrue("fixed gradient paints on backdrop", vv.backdrop.background is CssBackgroundDrawable)
            assertEquals(View.VISIBLE, vv.backdrop.visibility)
            assertEquals(View.LAYER_TYPE_HARDWARE, vv.backdrop.layerType)

            val shot = drawView(vv)
            val bot = shot.getPixel(4, vv.height - 4)
            assertTrue("fixed gradient reaches blue at viewport bottom (${Integer.toHexString(bot)})", Color.blue(bot) > 220)
        }
    }

    @Test
    fun scrollOverFixedSplitsAcrossScrollTargetAndBackdrop() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val tallLines = (1..40).joinToString("\\n\\n") { "Tall line $it" }
            val vv = setupView(
                controller.get(),
                "http://192.0.2.1:8123",
                """{"default_theme":"M","default_dark_theme":"M","themes":{"M":{"lovelace-background":"linear-gradient(180deg, rgba(255,0,0,0.5) 0%, rgba(0,0,255,0.5) 100%), linear-gradient(180deg, #00ff00 0%, #ffff00 100%) fixed"}}}""",
                """[{"type":"markdown","content":"$tallLines"}]""",
                w = 600,
                h = 400,
            )
            val content = (vv.viewCache[0] as ScrollView).getChildAt(0)
            assertTrue("scrolling top layer paints on scroll content", content.background is CssBackgroundDrawable)
            assertTrue("fixed bottom layer paints on backdrop", vv.backdrop.background is CssBackgroundDrawable)
            assertEquals(View.VISIBLE, vv.backdrop.visibility)
            assertEquals(View.LAYER_TYPE_HARDWARE, vv.backdrop.layerType)
        }
    }

    @Test
    fun fixedAboveScrollKeepsAllFixedResultWithoutPerScrollMatrix() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val tallLines = (1..40).joinToString("\\n\\n") { "Tall line $it" }
            val vv = setupView(
                controller.get(),
                "http://192.0.2.1:8123",
                """{"default_theme":"U","default_dark_theme":"U","themes":{"U":{"lovelace-background":"linear-gradient(180deg, rgba(255,0,0,0.5), rgba(0,0,255,0.5)) fixed, linear-gradient(180deg, #00ff00, #ffff00)"}}}""",
                """[{"type":"markdown","content":"$tallLines"}]""",
                w = 600,
                h = 400,
            )
            val content = (vv.viewCache[0] as ScrollView).getChildAt(0)
            assertNull("fixed-above-scroll leaves scroll content clear", content.background)
            assertTrue("fixed-above-scroll paints together on backdrop", vv.backdrop.background is CssBackgroundDrawable)
        }
    }

    @Test
    fun mixedPictureAndGradientCompositesInCssOrderAndSharesBackdropCache() {
        // Solid blue photo (bottom) under semi-transparent red gradient (top) -> purple.
        val bluePhoto = pngBytes(20, 20) { _, _ -> 0xFF0000FF.toInt() }
        // Tiny 4x4 bright green cross pattern on transparent (top) over solid blue gradient (bottom).
        val greenPat = pngBytes(4, 4) { x, y -> if (x == 0 || y == 0) 0xFF00FF00.toInt() else 0x00000000 }
        val (base, hits) = startServer(mapOf("/local/photo.png" to bluePhoto, "/local/pat.png" to greenPat))

        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vv = setupView(
                controller.get(),
                base,
                """{"default_theme":"Mix","default_dark_theme":"Mix","themes":{
                    "Mix":{"lovelace-background":"linear-gradient(180deg, rgba(255,0,0,0.5), rgba(255,0,0,0.5)) fixed, center / cover no-repeat fixed url('/local/photo.png') #000000"},
                    "Pat":{"lovelace-background":"url('/local/pat.png') 0 0 / 8px 8px repeat fixed, linear-gradient(180deg, #0000ff, #0000ff) fixed"},
                    "Flat":{"lovelace-background":"#123456"}
                }}""",
                """[{"type":"markdown","content":"Short"}]""",
                w = 300,
                h = 200,
            )
            drainMain { VitroImageCache.backdropCountForTests() >= 1 && hits.get() >= 1 }
            // Drain main post that repaints after cache put.
            shadowOf(Looper.getMainLooper()).idle()
            val mixShot = drawView(vv)
            val px = mixShot.getPixel(4, 100)
            assertTrue("50% red over blue -> red ~128 (${Integer.toHexString(px)})", Color.red(px) in 115..140)
            assertTrue("50% red over blue -> blue ~128 (${Integer.toHexString(px)})", Color.blue(px) in 115..140)

            // Switch theme to repeating pattern over gradient: pattern repeats over blue gradient, sharing VitroImageCache.
            vv.setUserTheme("Pat", true)
            drainMain { VitroImageCache.backdropCountForTests() >= 2 }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("both layers share VitroImageCache backdrop limit", VitroImageCache.backdropCountForTests() <= VitroImageCache.MAX_BACKDROPS)
            val patShot = drawView(vv)
            assertTrue("pattern line pixel is green", Color.green(patShot.getPixel(0, 0)) > 200)
            assertTrue("gap between pattern lines shows blue gradient", Color.blue(patShot.getPixel(5, 5)) > 200)

            // Switch to plain solid color: releases hardware backdrop layer completely.
            vv.setUserTheme("Flat", true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, vv.backdrop.visibility)
            assertEquals(View.LAYER_TYPE_NONE, vv.backdrop.layerType)
            assertNull(vv.backdrop.background)
        }
    }

    @Test
    fun shortPageMultipleDensitiesAndRtlKeepPhysicalCoordinates() {
        val redTile = pngBytes(10, 10) { _, _ -> 0xFFFF0000.toInt() }
        val (base, _) = startServer(mapOf("/local/tile.png" to redTile))
        HaLocale.set(FrontendLocale(language = "he"), notify = false)

        for (dpi in listOf(160, 240, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val vv = setupView(
                    controller.get(),
                    base,
                    """{"default_theme":"R","default_dark_theme":"R","themes":{"R":{"lovelace-background":"top left / 40px 40px no-repeat url('/local/tile.png'), linear-gradient(90deg, #00ff00, #0000ff)"}}}""",
                    """[{"type":"markdown","content":"Short"}]""",
                    w = 400,
                    h = 300,
                )
                drainMain { VitroImageCache.backdropCountForTests() >= 1 }
                shadowOf(Looper.getMainLooper()).idle()
                val content = (vv.viewCache[0] as ScrollView).getChildAt(0)
                assertEquals("$dpi dpi short page fills viewport height", 300, content.height)
                val shot = drawView(vv)
                // Top-left 40 CSS px stays physical top-left in RTL (red), bottom-right stays physical blue.
                assertTrue("$dpi dpi RTL top-left image stays physical left", Color.red(shot.getPixel(4, 4)) > 200)
                assertTrue("$dpi dpi RTL 90deg gradient stays physical right=blue", Color.blue(shot.getPixel(395, 290)) > 200)
                assertTrue("$dpi dpi RTL 90deg gradient stays physical left=green", Color.green(shot.getPixel(4, 290)) > 200)
            }
        }
    }

    @Test
    fun cardGlassFollowsScrollingGradient() {
        CardGlass.worker = Executor { it.run() }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vv = setupView(
                controller.get(),
                "http://192.0.2.1:8123",
                """{"default_theme":"Glass","default_dark_theme":"Glass","themes":{"Glass":{
                    "lovelace-background":"linear-gradient(180deg, #ff0000, #0000ff)",
                    "ha-card-background":"rgba(255,255,255,0.4)",
                    "ha-card-backdrop-filter":"blur(8px)"
                }}}""",
                """[{"type":"markdown","content":"Glass card"}]""",
                w = 400,
                h = 300,
            )
            vv.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("CardGlass renders blur picture for scrolling gradient", vv.backdropController.glass.picture)
        }
    }

    @Test
    fun svgFallbackChecksAllUrlLayersInViewBackground() {
        val svg = "data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg'><filter id='f'/></svg>"
        SvgFallback.record(SvgFallback.inlineKey(svg), "SVG filters")
        val view = JSONObject().put("background", """url('/local/a.png') center/cover no-repeat, url("$svg") 0 0 / 28px 48px repeat""")
        // Ensure backgroundReason inspects every url() layer, not just the first.
        assertNotNull(SvgFallback.backgroundReason(view))
    }

    @Test
    fun zoomChangeRescalesPatternAndViewFixedRuleLocksAllLayers() {
        val redTile = pngBytes(10, 10) { _, _ -> 0xFFFF0000.toInt() }
        val (base, _) = startServer(mapOf("/local/z.png" to redTile))
        val themes = """{"default_theme":"Z","default_dark_theme":"Z","themes":{"Z":{"lovelace-background":"top left / 20px 20px no-repeat fixed url('/local/z.png'), linear-gradient(90deg, #0000ff, #0000ff) fixed"}}}"""
        // At 1x zoom (160 dpi), 20 CSS px tile is 20 px wide (x=25 is blue); at 2x (320 dpi), it is 40 px wide (x=25 is red).
        for ((dpi, expectRed) in listOf(160 to false, 320 to true)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val vv = setupView(controller.get(), base, themes, """[{"type":"markdown","content":"Zoom"}]""", w = 200, h = 120)
                drainMain { VitroImageCache.backdropCountForTests() >= 1 }
                shadowOf(Looper.getMainLooper()).idle()
                val px = drawView(vv).getPixel(25, 10)
                if (expectRed) assertTrue("2x zoom: x=25 is inside 40px tile", Color.red(px) > 200)
                else assertTrue("1x zoom: x=25 is past 20px tile", Color.blue(px) > 200)
            }
        }
        // HA hui-view-background standalone `fixed` token locks all layers on view.background.
        val resolved = ThemeResolver.resolve(
            ThemeCatalog(),
            dark = true,
            viewBackground = "linear-gradient(180deg, rgba(255,0,0,0.5), rgba(0,0,255,0.5)), linear-gradient(180deg, #00ff00, #ffff00) fixed",
        )
        assertTrue("view.background with standalone fixed locks all layers", (resolved.background as ThemeBackground.Layers).css.allFixed)
    }
}

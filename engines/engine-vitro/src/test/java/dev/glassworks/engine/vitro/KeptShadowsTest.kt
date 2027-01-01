/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleFrame
import dev.glassworks.engine.vitro.cards.ChartTip
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MmpButton
import dev.glassworks.engine.vitro.cards.MmpColors
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kept shadow pictures for the remaining per-frame blur sites (#4418):
 * Bubble Card's frame ([BubbleFrame]), mini-media-player's raised buttons ([MmpButton]),
 * chart tooltips ([ChartTips], already cached by #5580), and low-memory trimming of [BoxShadows.tiles].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class KeptShadowsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan")))
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 180)))
        putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "media_title" to "Track")))
    }

    @After
    fun cleanUp() {
        ChartTips.close()
        BoxShadows.tiles.clear()
        BoxShadows.noneBefore = 0L
    }

    private fun theme(dark: Boolean, vars: Map<String, String> = emptyMap()): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars))), dark, "t")

    private fun ctxAt(dp: Float, dark: Boolean = true, vars: Map<String, String> = emptyMap()): VitroCardContext {
        val saved = activity.resources.displayMetrics.density
        activity.resources.displayMetrics.density = dp
        return try {
            testContext(activity, store, theme = theme(dark, vars))
        } finally {
            activity.resources.displayMetrics.density = saved
        }
    }

    private fun withDensity(dp: Float, block: () -> Unit) {
        val saved = activity.resources.displayMetrics.density
        activity.resources.displayMetrics.density = dp
        try {
            block()
        } finally {
            activity.resources.displayMetrics.density = saved
        }
    }

    private fun lay(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun allViews(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allViews(g.getChildAt(it)) } }.orEmpty())

    private class CountingCanvas(bmp: Bitmap, private val hardware: Boolean = false) : Canvas(bmp) {
        var drawPaths = 0
        var clipPaths = 0
        var drawBitmaps = 0

        override fun isHardwareAccelerated(): Boolean = hardware

        override fun drawPath(path: Path, paint: Paint) {
            drawPaths++
            super.drawPath(path, paint)
        }

        override fun clipPath(path: Path): Boolean {
            clipPaths++
            return super.clipPath(path)
        }

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
            drawBitmaps++
            super.drawBitmap(bitmap, src, dst, paint)
        }

        fun reset() {
            drawPaths = 0
            clipPaths = 0
            drawBitmaps = 0
        }
    }

    /** BubbleFrame shares one cached BoxShadows tile across cards and frames with zero per-frame blurs. */
    @Test
    fun bubbleFrameCachesTileAcrossCardsAndFrames() {
        val shadows = listOf(
            "small" to "0 2px 6px rgba(0,0,0,0.4)",
            "wide" to "0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)",
        )
        for ((label, css) in shadows) {
            BoxShadows.tiles.clear()
            val ctx = ctxAt(1.5f, dark = true, vars = mapOf(
                "bubble-box-shadow" to css,
                "bubble-main-background-color" to "transparent",
                "bubble-border-radius" to "25px",
            ))
            val json = """{"type":"custom:bubble-card","card_type":"button","entity":"switch.fan"}"""
            val cards = List(4) { BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject(json))) }
            val pad = 90
            val host = FrameLayout(activity).apply {
                clipChildren = false
                clipToPadding = false
                setPadding(pad, pad, pad, pad)
            }
            val before = BoxShadows.made
            val bmp = Bitmap.createBitmap(480 + 2 * pad, 120 + 2 * pad, Bitmap.Config.ARGB_8888)
            val canvas = CountingCanvas(bmp)
            for ((i, card) in cards.withIndex()) {
                host.removeAllViews()
                host.addView(card)
                ShadowLooper.idleMainLooper()
                // Different card widths >= 2*corner+1 share the same tile.
                lay(host, 360 + i * 24 + 2 * pad, 80 + 2 * pad)
                card.castShadow!!.invoke(canvas)
                canvas.reset()
                repeat(3) {
                    card.castShadow!!.invoke(canvas)
                }
                assertEquals("$label card $i: zero per-frame blur drawPath", 0, canvas.drawPaths)
                assertEquals("$label card $i: zero per-frame clipPath", 0, canvas.clipPaths)
                assertTrue("$label card $i: copies cached tile bitmaps", canvas.drawBitmaps >= 8 * 3)
            }
            assertEquals("$label: 4 cards share 1 tile", 1, BoxShadows.made - before)
        }
    }

    /** Raised mini-media-player buttons share one cached BoxShadows tile across buttons and frames. */
    @Test
    fun mmpRaisedButtonsShareOneCachedTileAcrossButtonsAndFrames() {
        BoxShadows.tiles.clear()
        val shortcutsJson = """{
            "type": "custom:mini-media-player",
            "entity": "media_player.den",
            "shortcuts": {
                "columns": 3,
                "buttons": [
                    {"name": "Jazz", "type": "music", "id": "1"},
                    {"name": "News", "type": "music", "id": "2"},
                    {"name": "Rock", "type": "music", "id": "3"},
                    {"name": "Classical", "type": "music", "id": "4"},
                    {"name": "Ambient", "type": "music", "id": "5"},
                    {"name": "Podcasts", "type": "music", "id": "6"}
                ]
            }
        }"""
        withDensity(1.5f) {
            val ctx = testContext(activity, store, theme = theme(dark = true))
            val card = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(shortcutsJson)))
            lay(card, 480, 320)
            val buttons = allViews(card).filterIsInstance<MmpButton>()
            assertEquals("6 raised shortcut buttons", 6, buttons.size)
            val bmp = Bitmap.createBitmap(260, 120, Bitmap.Config.ARGB_8888)
            val canvas = CountingCanvas(bmp)
            val before = BoxShadows.made
            for ((i, button) in buttons.withIndex()) {
                button.draw(canvas)
                canvas.reset()
                repeat(3) {
                    button.draw(canvas)
                }
                assertEquals("button $i: zero per-frame blur drawPath", 0, canvas.drawPaths)
                assertEquals("button $i: zero per-frame clipPath", 0, canvas.clipPaths)
                assertTrue("button $i: copies cached tile bitmaps", canvas.drawBitmaps >= 8 * 3)
            }
            assertEquals("all 6 raised buttons share 1 tile", 1, BoxShadows.made - before)
        }
    }

    /** ChartTips (#5580) already caches its tooltip shadow via BoxShadows. */
    @Test
    fun chartTooltipAlreadyCachesItsShadowTile() {
        BoxShadows.tiles.clear()
        withDensity(1.5f) {
            val ctx = testContext(activity, store, theme = theme(dark = true))
            val chart = ChartView(ctx.context, ctx.dp)
            val root = FrameLayout(activity).apply { addView(chart, FrameLayout.LayoutParams(600, 360)) }
            activity.setContentView(root)
            lay(root, 600, 360)
            val tip = ChartTip(listOf(ChartTip.Part("10:00", listOf(ChartTip.Row(Color.CYAN, "Inside", "21 °C")))))
            ChartTips.show(ctx, chart, tip, 120f, 120f)
            val shadowed = ChartTips.placed!!.first
            lay(shadowed, shadowed.measuredWidth.coerceAtLeast(180), shadowed.measuredHeight.coerceAtLeast(90))
            val bmp = Bitmap.createBitmap(shadowed.width + 40, shadowed.height + 40, Bitmap.Config.ARGB_8888)
            val canvas = CountingCanvas(bmp)
            val before = BoxShadows.made
            shadowed.draw(canvas)
            assertEquals("frame 1 builds 1 tile", 1, BoxShadows.made - before)
            canvas.reset()
            repeat(4) { shadowed.draw(canvas) }
            assertEquals("reuses cached tile on subsequent frames", 1, BoxShadows.made - before)
            assertEquals("zero per-frame blur drawPath", 0, canvas.drawPaths)
            assertEquals("zero per-frame clipPath", 0, canvas.clipPaths)
            assertTrue("copies cached tile bitmaps", canvas.drawBitmaps >= 8 * 4)
        }
    }

    /**
     * A Bubble card/slider/pop-up whose box changes size during an animation must not allocate a new tile per frame:
     * while resizing below 2*corner+1 it falls back to in-place draw until settled for SETTLED_MS, then caches once;
     * when already >= 2*corner+1 it stretches the existing cached tile with zero allocations and zero blurs.
     */
    @Test
    fun bubbleFrameResizeAnimationDoesNotBuildATilePerFrame() {
        for ((label, css) in listOf(
            "small" to "0 2px 6px rgba(0,0,0,0.4)",
            "wide" to "0 14px 38px rgba(0,0,0,0.34)",
        )) {
            BoxShadows.tiles.clear()
            val dp = 1.5f
            val corner = 25f * dp
            val frame = BubbleFrame.of("button", theme(dark = true, vars = mapOf("bubble-box-shadow" to css)))
            val box = View(activity)
            val host = FrameLayout(activity).apply {
                clipChildren = false
                addView(box)
            }
            activity.setContentView(host)
            var settles = 0
            val cast = frame.shadowOf(box, corner, dp) { settles++ }!!
            val bmp = Bitmap.createBitmap(500, 320, Bitmap.Config.ARGB_8888)
            val canvas = CountingCanvas(bmp)
            fun frameAt(w: Int, h: Int) {
                box.layout(60, 60, 60 + w, 60 + h)
                bmp.eraseColor(Color.WHITE)
                cast(canvas)
            }

            // Initial rest frame at h = 60 (below 2 * corner + 1).
            val before = BoxShadows.made
            frameAt(300, 60)
            assertEquals("$label: initial rest frame builds 1 tile", 1, BoxShadows.made - before)
            assertEquals("$label: initial frame schedules no settle", 0, settles)

            // Animate height frame-by-frame (16 ms apart) across 8 frames: must NOT make a tile per frame.
            for (h in listOf(62, 65, 68, 72, 76, 80, 84, 88)) {
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                frameAt(300, h)
                assertTrue("$label: shadow still visible during resize at h=$h", Color.red(bmp.getPixel(210, 60 + h + 2)) < 250)
            }
            assertEquals("$label: zero new tiles built during resize animation", 1, BoxShadows.made - before)
            assertEquals("$label: settle callback debounced while animating", 0, settles)

            // Wait SETTLED_MS so size settles: settle callback must fire once to trigger the final redraw.
            ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS + 20, TimeUnit.MILLISECONDS)
            assertEquals("$label: settle callback fired once after SETTLED_MS", 1, settles)
            frameAt(300, 88)
            assertEquals("$label: settled size builds 1 tile", 2, BoxShadows.made - before)
            canvas.reset()
            repeat(3) { frameAt(300, 88) }
            assertEquals("$label: settled redraws use 0 drawPath", 0, canvas.drawPaths)
            assertEquals("$label: settled redraws build 0 extra tiles", 2, BoxShadows.made - before)

            // When box is already >= 2*corner+1 in both dimensions (e.g. a pop-up or large card),
            // resizing stretches the existing cached tile with 0 new tiles and 0 blurs.
            var largeSettles = 0
            val largeCast = frame.shadowOf(box, corner, dp) { largeSettles++ }!!
            fun largeFrameAt(w: Int, h: Int) {
                box.layout(60, 60, 60 + w, 60 + h)
                bmp.eraseColor(Color.WHITE)
                largeCast(canvas)
            }
            val largeStart = BoxShadows.made
            largeFrameAt(320, 260)
            assertEquals("$label: large initial builds 1 tile", 1, BoxShadows.made - largeStart)
            canvas.reset()
            for (w in listOf(330, 345, 360, 380)) {
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                largeFrameAt(w, 260)
            }
            assertEquals("$label: large resize builds 0 extra tiles", 1, BoxShadows.made - largeStart)
            assertEquals("$label: large resize uses 0 blur drawPath", 0, canvas.drawPaths)
            ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS + 20, TimeUnit.MILLISECONDS)
            assertEquals("$label: large resize schedules no settle", 0, largeSettles)
            assertEquals(1, host.childCount)
        }
    }

    /**
     * After a resize settles (SETTLED_MS), the real host view is invalidated so it redraws and caches the settled tile:
     * standalone BubbleCardView, pop-up header's shell parent, and a resized MmpButton (even across a brief detach/reattach).
     */
    @Test
    fun settleRedrawInvalidatesBubbleCardPopUpShellAndResizedMmpButton() {
        BoxShadows.tiles.clear()
        class InvalidatingHost : FrameLayout(activity) {
            var count = 0

            override fun onDescendantInvalidated(child: View, target: View) {
                count++
                super.onDescendantInvalidated(child, target)
            }

            @Deprecated("Deprecated in Java")
            override fun invalidateChildInParent(location: IntArray?, dirty: Rect?): android.view.ViewParent? {
                count++
                @Suppress("DEPRECATION")
                return super.invalidateChildInParent(location, dirty)
            }
        }

        val root = FrameLayout(activity)
        activity.setContentView(root)
        ShadowLooper.idleMainLooper()
        val bmp = Bitmap.createBitmap(420, 220, Bitmap.Config.ARGB_8888)
        val canvas = CountingCanvas(bmp)

        // 1. Standalone BubbleCardView invalidates itself once SETTLED_MS elapses after a block resize.
        val bubbleCtx = ctxAt(1.5f, dark = true, vars = mapOf("bubble-box-shadow" to "0 2px 6px rgba(0,0,0,0.4)"))
        val cardHost = InvalidatingHost()
        val card = BubbleCardView(bubbleCtx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:bubble-card","card_type":"button","entity":"switch.fan"}""")))
        cardHost.addView(card, FrameLayout.LayoutParams(300, 120))
        root.addView(cardHost, FrameLayout.LayoutParams(340, 160))
        val cardBlock = card.getChildAt(0)
        cardBlock.layoutParams = FrameLayout.LayoutParams(300, 60)
        ShadowLooper.idleMainLooper()
        lay(root, 400, 200)
        root.draw(canvas)
        val afterFirst = BoxShadows.made
        cardBlock.layoutParams = FrameLayout.LayoutParams(300, 76)
        ShadowLooper.idleMainLooper()
        lay(root, 400, 200)
        root.draw(canvas)
        assertEquals("standalone BubbleCard builds no tile mid-resize", afterFirst, BoxShadows.made)
        cardHost.count = 0
        ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS - 20, TimeUnit.MILLISECONDS)
        assertEquals("standalone BubbleCard not invalidated before SETTLED_MS", 0, cardHost.count)
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        assertTrue("standalone BubbleCard invalidated after SETTLED_MS", cardHost.count > 0)
        root.draw(canvas)
        assertEquals("standalone BubbleCard caches settled tile on redraw", afterFirst + 1, BoxShadows.made)

        // 2. Pop-up header BubbleCardView invalidates its shell parent (not itself), since shell draws header.castShadow.
        var shellInvalidates = 0
        val shell = object : FrameLayout(activity) {
            override fun invalidate() {
                shellInvalidates++
                super.invalidate()
            }
        }
        val popUpHeader = BubbleCardView(
            bubbleCtx,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#den","name":"Den","entity":"switch.fan"}""")),
        )
        shell.addView(popUpHeader, FrameLayout.LayoutParams(300, 120))
        root.addView(shell, FrameLayout.LayoutParams(340, 160))
        val headerBlock = popUpHeader.getChildAt(0)
        headerBlock.layoutParams = FrameLayout.LayoutParams(300, 60)
        ShadowLooper.idleMainLooper()
        lay(root, 400, 200)
        popUpHeader.castShadow!!.invoke(canvas)
        val afterHeaderFirst = BoxShadows.made
        headerBlock.layoutParams = FrameLayout.LayoutParams(300, 78)
        ShadowLooper.idleMainLooper()
        lay(root, 400, 200)
        popUpHeader.castShadow!!.invoke(canvas)
        assertEquals("pop-up header builds no tile mid-resize", afterHeaderFirst, BoxShadows.made)
        shellInvalidates = 0
        ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS - 20, TimeUnit.MILLISECONDS)
        assertEquals("pop-up shell not invalidated before SETTLED_MS", 0, shellInvalidates)
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        assertTrue("pop-up shell invalidated after SETTLED_MS", shellInvalidates > 0)
        popUpHeader.castShadow!!.invoke(canvas)
        assertEquals("pop-up header caches settled tile on redraw", afterHeaderFirst + 1, BoxShadows.made)

        // 3. Resized MmpButton invalidates itself after SETTLED_MS, even if detached and reattached within 100 ms.
        withDensity(1.5f) {
            val mmpCtx = testContext(activity, store, theme = theme(dark = true))
            val btnHost = InvalidatingHost()
            val btn = MmpButton(mmpCtx, unit = 40f, font = 14f, raised = true)
            btn.colors(MmpColors(Color.WHITE, Color.CYAN, Color.DKGRAY, over = false), active = false)
            btnHost.addView(btn, FrameLayout.LayoutParams(100, 28))
            root.addView(btnHost, FrameLayout.LayoutParams(140, 80))
            ShadowLooper.idleMainLooper()
            lay(root, 400, 200)
            root.draw(canvas)
            val afterBtnFirst = BoxShadows.made
            // Resize below 2 * (ceil(6) + 14) + 1 = 41 px so h is unclamped and enters settle.
            btn.layoutParams = FrameLayout.LayoutParams(100, 34)
            ShadowLooper.idleMainLooper()
            lay(root, 400, 200)
            root.draw(canvas)
            assertEquals("MmpButton builds no tile mid-resize", afterBtnFirst, BoxShadows.made)
            // Briefly detach and reattach within SETTLED_MS: settle redraw must still fire.
            btnHost.removeView(btn)
            btnHost.addView(btn, FrameLayout.LayoutParams(100, 34))
            ShadowLooper.idleMainLooper()
            lay(root, 400, 200)
            root.draw(canvas)
            btnHost.count = 0
            ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS - 20, TimeUnit.MILLISECONDS)
            assertEquals("MmpButton not invalidated before SETTLED_MS", 0, btnHost.count)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
            assertTrue("MmpButton invalidated after SETTLED_MS despite brief detach/reattach", btnHost.count > 0)
            root.draw(canvas)
            assertEquals("MmpButton caches settled tile on redraw", afterBtnFirst + 1, BoxShadows.made)
        }
    }

    /**
     * Pixel comparison before (in-place blur) vs after (cached tile) across densities 1, 1.33, 1.5, 2 and 2.625,
     * light and dark theme colors (via `currentColor`), rounded corners, and see-through backgrounds.
     * Asserts interior stays clear, sides and corners stay within tolerance, and spatial edge shift is strictly < 2 device px.
     */
    @Test
    fun cachedShadowsMatchPerFrameBlurAcrossDensitiesLightDarkAndSeeThrough() {
        val densities = listOf(1f, 1.33f, 1.5f, 2f, 2.625f)
        val report = StringBuilder()
        var worstBubbleChannel = 0
        var worstBubbleShiftPx = 0
        var worstMmpChannel = 0
        var worstMmpSideChannel = 0
        var worstMmpShiftPx = 0

        fun edgeDistance(bmp: Bitmap, startX: Int, startY: Int, dx: Int, dy: Int, maxDist: Int, threshold: Int): Int {
            for (d in 0..maxDist) {
                if (Color.alpha(bmp.getPixel(startX + d * dx, startY + d * dy)) < threshold) return d
            }
            return maxDist
        }

        fun gaussianPast(d: Double, sigma: Double): Double {
            var sum = 0.0
            val step = sigma / 200.0
            var x = d
            while (x < d + 6.0 * sigma) {
                sum += kotlin.math.exp(-0.5 * (x / sigma) * (x / sigma)) * step
                x += step
            }
            return sum / (sigma * Math.sqrt(2.0 * Math.PI))
        }

        data class BubbleCase(val label: String, val dark: Boolean, val css: String, val rCss: Float)
        val bubbleCases = listOf(
            BubbleCase("bubble-small-light", false, "0 2px 6px rgba(0,0,0,0.4)", 25f),
            BubbleCase("bubble-small-dark", true, "0 2px 6px currentColor", 25f),
            BubbleCase("bubble-wide-light", false, "0 14px 38px rgba(0,0,0,0.34)", 16f),
            BubbleCase("bubble-wide-dark", true, "0 14px 38px rgba(120,180,255,0.4)", 16f),
        )
        val failures = ArrayList<String>()
        for (dp in densities) {
            // --- 1. BubbleFrame: theme-dependent colors (light dark-ink vs dark light-ink) + wide shadow ---
            for ((label, isDark, shadowCss, radiusCss) in bubbleCases) {
                val wide = label.startsWith("bubble-wide")
                BoxShadows.tiles.clear()
                val t = theme(isDark, vars = mapOf("bubble-box-shadow" to shadowCss))
                val layers = BoxShadows.parse(shadowCss, t.primaryTextColor, em = Float.NaN)!!
                val pad = ceil((if (wide) 76f else 20f) * dp).toInt()
                val w = (220f * dp).roundToInt()
                val h = (64f * dp).roundToInt()
                val corner = radiusCss * dp
                val bmpW = w + 2 * pad
                val bmpH = h + 2 * pad

                // Before: uncached in-place BoxShadows (radiusPx = POSITIVE_INFINITY).
                val beforeBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val at = RectF(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat())
                val radii = FloatArray(8) { min(corner, min(at.width(), at.height()) / 2f) }
                BoxShadows(layers, dp).draw(Canvas(beforeBmp), at, radii)

                // After: BubbleFrame.shadowOf (see-through box).
                val afterBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val box = View(activity).apply { layout(pad, pad, pad + w, pad + h) }
                BubbleFrame.of("button", t).shadowOf(box, corner, dp)!!.invoke(Canvas(afterBmp))

                // Interior must stay completely clear for see-through backgrounds.
                assertEquals("$label dp=$dp interior clear", 0, Color.alpha(afterBmp.getPixel(pad + w / 2, pad + h / 2)))

                var maxDiff = 0
                for (y in 0 until bmpH) {
                    for (x in 0 until bmpW) {
                        val a = beforeBmp.getPixel(x, y)
                        val b = afterBmp.getPixel(x, y)
                        val aA = Color.alpha(a)
                        val bA = Color.alpha(b)
                        val d = maxOf(
                            abs(aA - bA),
                            abs(Color.red(a) * aA - Color.red(b) * bA) / 255,
                            abs(Color.green(a) * aA - Color.green(b) * bA) / 255,
                            abs(Color.blue(a) * aA - Color.blue(b) * bA) / 255,
                        )
                        if (d > maxDiff) maxDiff = d
                    }
                }
                worstBubbleChannel = maxOf(worstBubbleChannel, maxDiff)

                val probeAlpha = (Color.alpha(beforeBmp.getPixel(pad + w / 2, pad + h + 1)) / 2).coerceAtLeast(8)
                val maxDist = pad - 1
                val bBefore = edgeDistance(beforeBmp, pad + w / 2, pad + h, 0, 1, maxDist, probeAlpha)
                val bAfter = edgeDistance(afterBmp, pad + w / 2, pad + h, 0, 1, maxDist, probeAlpha)
                val rBefore = edgeDistance(beforeBmp, pad + w, pad + h / 2, 1, 0, maxDist, probeAlpha)
                val rAfter = edgeDistance(afterBmp, pad + w, pad + h / 2, 1, 0, maxDist, probeAlpha)
                val shift = maxOf(abs(bBefore - bAfter), abs(rBefore - rAfter))
                worstBubbleShiftPx = maxOf(worstBubbleShiftPx, shift)

                val channelCap = if (wide) 14 else 6
                var cssShift = 0
                if (wide) {
                    val sigma = 38.0 * dp / 2.0
                    val dyPx = 14.0 * dp
                    val alphaScale = Color.alpha(layers.single().color) / 255.0
                    fun cssDist(threshold: Int): Int {
                        for (d in 0..maxDist) {
                            val a = (alphaScale * gaussianPast(d + 0.5 - dyPx, sigma) * 255.0).roundToInt()
                            if (a < threshold) return d
                        }
                        return maxDist
                    }
                    cssShift = abs(cssDist(probeAlpha) - bAfter)
                    if (cssShift >= 2) failures += "$label dp=$dp cssEdgeShift=${cssShift}px >= 2px"
                } else if (shift >= 2) {
                    failures += "$label dp=$dp edgeShift=${shift}px >= 2px"
                }
                if (maxDiff > channelCap) failures += "$label dp=$dp maxChannelDiff=$maxDiff > $channelCap"
                report.append("$label dp=$dp chDiff=$maxDiff/255 swShift=${shift}px cssShift=${cssShift}px\n")
            }

            // --- 2. MmpButton (raised, 4dp rounded corners, transparent fill; ELEVATION is fixed black across themes) ---
            withDensity(dp) {
                BoxShadows.tiles.clear()
                val ctx = testContext(activity, store, theme = theme(dark = true))
                val pad = ceil(16f * dp).toInt()
                val w = (120f * dp).roundToInt()
                val h = (38f * dp).roundToInt()
                val bmpW = w + 2 * pad
                val bmpH = h + 2 * pad

                val elevation = listOf(
                    BoxShadow(0f, 3f, 1f, -2f, Color.argb(51, 0, 0, 0)),
                    BoxShadow(0f, 2f, 2f, 0f, Color.argb(36, 0, 0, 0)),
                    BoxShadow(0f, 1f, 5f, 0f, Color.argb(31, 0, 0, 0)),
                )
                val beforeBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val r = 4f * dp
                BoxShadows(elevation, dp).draw(
                    Canvas(beforeBmp),
                    RectF(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat()),
                    FloatArray(8) { r },
                )

                val btn = MmpButton(ctx, unit = 40f, font = 14f, raised = true)
                btn.colors(MmpColors(Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT, over = false), active = false)
                lay(btn, w, h)
                val afterBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                Canvas(afterBmp).apply {
                    translate(pad.toFloat(), pad.toFloat())
                    btn.draw(this)
                }

                // Interior must stay clear for see-through button fill.
                assertEquals("mmp dp=$dp interior clear", 0, Color.alpha(afterBmp.getPixel(pad + w / 2, pad + h / 2)))

                var maxDiff = 0
                var maxSideDiff = 0
                var worstX = 0
                var worstY = 0
                var worstA = 0
                var worstB = 0
                val cornerBand = ceil(r).toInt() + 2
                for (y in 0 until bmpH) {
                    for (x in 0 until bmpW) {
                        val a = beforeBmp.getPixel(x, y)
                        val b = afterBmp.getPixel(x, y)
                        val d = maxOf(
                            abs(Color.alpha(a) - Color.alpha(b)),
                            abs(Color.red(a) - Color.red(b)),
                            abs(Color.green(a) - Color.green(b)),
                            abs(Color.blue(a) - Color.blue(b)),
                        )
                        if (d > maxDiff) {
                            maxDiff = d
                            worstX = x
                            worstY = y
                            worstA = a
                            worstB = b
                        }
                        val onHorizontalSide = x in (pad + cornerBand) until (pad + w - cornerBand)
                        val onVerticalSide = y in (pad + cornerBand) until (pad + h - cornerBand)
                        if ((onHorizontalSide || onVerticalSide) && d > maxSideDiff) maxSideDiff = d
                    }
                }
                worstMmpChannel = maxOf(worstMmpChannel, maxDiff)
                worstMmpSideChannel = maxOf(worstMmpSideChannel, maxSideDiff)

                // Check spatial edge shift on all four sides.
                val bottomProbe = (Color.alpha(beforeBmp.getPixel(pad + w / 2, pad + h + 1)) / 2).coerceAtLeast(6)
                val sideProbe = (Color.alpha(beforeBmp.getPixel(pad + w + 1, pad + h / 2)) / 2).coerceAtLeast(6)
                val topProbe = (Color.alpha(beforeBmp.getPixel(pad + w / 2, pad - 1)) / 2).coerceAtLeast(6)
                val shift = maxOf(
                    abs(edgeDistance(beforeBmp, pad + w / 2, pad + h, 0, 1, pad - 1, bottomProbe) - edgeDistance(afterBmp, pad + w / 2, pad + h, 0, 1, pad - 1, bottomProbe)),
                    abs(edgeDistance(beforeBmp, pad + w / 2, pad - 1, 0, -1, pad - 1, topProbe) - edgeDistance(afterBmp, pad + w / 2, pad - 1, 0, -1, pad - 1, topProbe)),
                    abs(edgeDistance(beforeBmp, pad + w, pad + h / 2, 1, 0, pad - 1, sideProbe) - edgeDistance(afterBmp, pad + w, pad + h / 2, 1, 0, pad - 1, sideProbe)),
                    abs(edgeDistance(beforeBmp, pad - 1, pad + h / 2, -1, 0, pad - 1, sideProbe) - edgeDistance(afterBmp, pad - 1, pad + h / 2, -1, 0, pad - 1, sideProbe)),
                )
                worstMmpShiftPx = maxOf(worstMmpShiftPx, shift)

                report.append(
                    "mmp dp=$dp chDiff=$maxDiff/255 sideDiff=$maxSideDiff/255 at ($worstX,$worstY) box=[$pad,$pad..${pad + w},${pad + h}] " +
                        "a=${Integer.toHexString(worstA)} b=${Integer.toHexString(worstB)} shift=${shift}px\n",
                )
                // Sides must match tightly (<= 2/255); corners allow Skia's small-radius blur rounding (<= 12/255, matching BoxShadowsTest).
                if (maxSideDiff > 2) failures += "mmp dp=$dp maxSideDiff=$maxSideDiff > 2"
                if (maxDiff > 12) failures += "mmp dp=$dp maxChannelDiff=$maxDiff > 12"
                if (shift >= 2) failures += "mmp dp=$dp edgeShift=${shift}px >= 2px"
            }
        }
        println(
            "KeptShadows pixel parity (bubble maxCh=$worstBubbleChannel/255 shift=${worstBubbleShiftPx}px; " +
                "mmp maxCh=$worstMmpChannel/255 sideCh=$worstMmpSideChannel/255 shift=${worstMmpShiftPx}px):\n$report",
        )
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Android 8.1 and older: BubbleFrame and MmpButton blurred shadows stay off on hardware canvases (0 draws, 0 tiles). */
    @Test
    @Config(sdk = [26, 27])
    fun android81AndOlderKeepsBubbleAndMmpBlurredShadowsOff() {
        BoxShadows.tiles.clear()
        val bmp = Bitmap.createBitmap(300, 160, Bitmap.Config.ARGB_8888)
        val hw = CountingCanvas(bmp, hardware = true)
        val before = BoxShadows.made

        // BubbleFrame small & wide blurred shadows: stay OFF on API 26/27 hardware canvas.
        for (css in listOf("0 2px 6px rgba(0,0,0,0.4)", "0 14px 38px rgba(0,0,0,0.34)")) {
            hw.reset()
            val box = View(activity).apply { layout(40, 40, 240, 100) }
            BubbleFrame.of("button", theme(dark = true, vars = mapOf("bubble-box-shadow" to css)))
                .shadowOf(box, 25f, 1.5f)!!.invoke(hw)
            assertEquals("API<=27 BubbleFrame '$css' draws 0 bitmaps", 0, hw.drawBitmaps)
            assertEquals("API<=27 BubbleFrame '$css' draws 0 paths", 0, hw.drawPaths)
        }
        assertEquals("API<=27 BubbleFrame allocates 0 tiles", before, BoxShadows.made)

        // BubbleFrame sharp ring still draws on API 26/27 hardware canvas, unchanged from before.
        hw.reset()
        val sharpBox = View(activity).apply { layout(40, 40, 240, 100) }
        BubbleFrame.of("button", theme(dark = true, vars = mapOf("bubble-box-shadow" to "0 0 0 3px red")))
            .shadowOf(sharpBox, 16f, 1f)!!.invoke(hw)
        assertTrue("API<=27 BubbleFrame sharp ring still draws", hw.drawPaths > 0)

        // MmpButton raised shadow: stays OFF on API 26/27 hardware canvas.
        hw.reset()
        val ctx = ctxAt(1.5f, dark = true)
        val btn = MmpButton(ctx, unit = 40f, font = 14f, raised = true)
        btn.colors(MmpColors(Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT, over = false), active = false)
        lay(btn, 140, 48)
        btn.draw(hw)
        assertEquals("API<=27 MmpButton draws 0 shadow bitmaps", 0, hw.drawBitmaps)
        assertEquals("API<=27 MmpButton draws 0 shadow paths", 0, hw.drawPaths)
        assertEquals("API<=27 MmpButton allocates 0 tiles", before, BoxShadows.made)
    }

    /** Low-memory signal drops cached shadow tiles; live views cleanly rebuild on their next draw. */
    @Test
    fun lowMemorySignalDropsCachedShadowTilesAndLiveViewsRebuild() {
        BoxShadows.tiles.clear()
        val ctx = ctxAt(1.5f, dark = true, vars = mapOf("bubble-box-shadow" to "0 2px 6px rgba(0,0,0,0.4)"))
        val box = View(activity).apply { layout(40, 40, 260, 110) }
        val bubbleCast = BubbleFrame.of("button", ctx.theme).shadowOf(box, 25f * 1.5f, 1.5f)!!
        val btn = MmpButton(ctx, unit = 40f, font = 14f, raised = true)
        btn.colors(MmpColors(Color.WHITE, Color.CYAN, Color.DKGRAY, over = false), active = false)
        lay(btn, 140, 48)

        val bmp = Bitmap.createBitmap(340, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        bubbleCast(canvas)
        btn.draw(canvas)

        val held = BoxShadows.tiles.values.mapNotNull { it.get() }
        assertEquals("2 shadow tiles cached (bubble + mmp)", 2, held.size)
        assertTrue("tiles active before trim", held.none { it.dropped })

        // UI_HIDDEN (screen off / Settings) keeps shadow tiles intact.
        VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("UI_HIDDEN keeps shadow tiles", 2, BoxShadows.tiles.size)
        assertTrue("UI_HIDDEN does not drop tiles", held.none { it.dropped })

        // RUNNING_LOW drops all shadow tiles.
        VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals("RUNNING_LOW clears BoxShadows.tiles", 0, BoxShadows.tiles.size)
        assertTrue("RUNNING_LOW marks held tiles dropped", held.all { it.dropped })

        // Live views rebuild cleanly on their next draw.
        val beforeRebuild = BoxShadows.made
        bubbleCast(canvas)
        btn.draw(canvas)
        assertEquals("live views rebuild 2 tiles after low-memory drop", 2, BoxShadows.made - beforeRebuild)
        assertEquals("2 rebuilt tiles back in map", 2, BoxShadows.tiles.size)
    }

    /** Tile is reused until size (below 2*corner+1), color, radius, theme, or density changes. */
    @Test
    fun redrawnOnlyWhenSizeColorRadiusThemeOrDensityChanges() {
        BoxShadows.tiles.clear()
        val bmp = Bitmap.createBitmap(420, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val box = View(activity).apply { layout(40, 40, 300, 120) }

        val held = ArrayList<Any>()
        fun drawBubble(shadow: String, corner: Float, dp: Float) {
            val f = BubbleFrame.of("button", theme(dark = true, vars = mapOf("bubble-box-shadow" to shadow)))
            val cast = f.shadowOf(box, corner, dp)!!
            held += cast
            cast(canvas)
        }

        val start = BoxShadows.made
        drawBubble("0 2px 6px rgba(0,0,0,0.4)", 24f, 1.5f)
        assertEquals("initial build", 1, BoxShadows.made - start)

        // Same inputs -> reuses existing tile (0 new builds).
        drawBubble("0 2px 6px rgba(0,0,0,0.4)", 24f, 1.5f)
        assertEquals("unchanged inputs reuse tile", 1, BoxShadows.made - start)

        // Color changes -> new tile.
        drawBubble("0 2px 6px rgba(255,0,0,0.4)", 24f, 1.5f)
        assertEquals("color change builds tile", 2, BoxShadows.made - start)

        // Radius changes -> new tile.
        drawBubble("0 2px 6px rgba(0,0,0,0.4)", 12f, 1.5f)
        assertEquals("radius change builds tile", 3, BoxShadows.made - start)

        // Density changes -> new tile.
        drawBubble("0 2px 6px rgba(0,0,0,0.4)", 24f, 2f)
        assertEquals("density change builds tile", 4, BoxShadows.made - start)

        // Unclamped size changes -> new tile.
        box.layout(40, 40, 300, 88)
        drawBubble("0 2px 6px rgba(0,0,0,0.4)", 24f, 1.5f)
        assertEquals("unclamped height change builds tile", 5, BoxShadows.made - start)
    }
}

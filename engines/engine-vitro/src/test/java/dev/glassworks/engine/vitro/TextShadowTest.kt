/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdLineText
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssTextShadow
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardCast
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CastingText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.INK_FREE
import dev.glassworks.engine.vitro.ui.InkText
import dev.glassworks.engine.vitro.ui.TextCast
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** card-mod's `text-shadow` on `ha-card`, inherited by the card's text (#5427). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextShadowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val content = "## Evening\n\nPlain and **bold** and [a link](https://example.com).\n\n- One\n\n| A | B |\n|---|---|\n| C | `code` |"

    private fun texts(v: View): List<TextView> =
        if (v is TextView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()

    private fun config(json: JSONObject, css: String, inner: String? = null) = LovelaceParser.parseCard(
        json.put("card_mod", JSONObject().put("style", JSONObject().put(".", css).apply { if (inner != null) put("ha-markdown$", inner) })),
    )

    private fun show(card: CardSurface, config: CardConfig): CardSurface = card.apply {
        applyCardMod(config)
        activity.setContentView(this, ViewGroup.LayoutParams(500, ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
    }

    private fun markdown(css: String, inner: String? = null): CardSurface {
        val c = config(JSONObject().put("type", "markdown").put("title", "Hall").put("content", content), css, inner)
        return show(MarkdownCardView(testContext(activity, store), c), c)
    }

    private fun weather(css: String): CardSurface {
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 14.2, "temperature_unit" to "°C", "supported_features" to 1)))
        store.putLocal(EntityState("sun.sun", "above_horizon", emptyMap()))
        val c = config(JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home"), css)
        return show(ClockWeatherCardView(testContext(activity, store), c), c)
    }

    private fun shadows(card: View) = texts(card).filter { it.text.isNotEmpty() }.map { (it as CastingText).cast?.shadow }

    @Test
    fun theCheckerTakesWhatIsDrawnAndNothingMore() {
        val text = javaClass.getResource("/dev/glassworks/engine/vitro/compat/text-shadow-cases.json")!!.readText()
        val cases = JSONObject(text).getJSONArray("cases")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val css = "ha-card { text-shadow: ${case.getString("css")}; }"
            for (json in listOf("""{"type": "markdown", "content": "x"}""", """{"type": "custom:clock-weather-card", "entity": "weather.home"}""")) {
                assertEquals("$css on $json", case.getBoolean("drawn"), CardCompat.cardModReasons(config(JSONObject(json), css)).isEmpty())
            }
        }
        val styles = JSONObject(text).getJSONArray("styles")
        for (i in 0 until styles.length()) {
            val case = styles.getJSONObject(i)
            val card = LovelaceParser.parseCard(JSONObject().put("type", "markdown").put("content", "x").put("card_mod", JSONObject().put("style", case.get("style"))))
            assertEquals("${case.get("style")}", case.getBoolean("drawn"), CardCompat.cardModReasons(card).isEmpty())
        }
        for (json in listOf("""{"type": "clock"}""", """{"type": "tile", "entity": "light.a"}""")) {
            assertTrue(json, CardCompat.cardModReasons(config(JSONObject(json), "ha-card { text-shadow: 0 0 4px #000; }")).isNotEmpty())
        }
    }

    @Test
    fun everyTextOfTheCardInheritsIt() {
        val shadow = CssTextShadow(0f, 0f, 4f, Color.BLACK)
        for (card in listOf(markdown("ha-card { text-shadow: 0 0 4px #000; }"), weather("ha-card { text-shadow: 0 0 4px #000; }"))) {
            val all = shadows(card)
            assertTrue("${all.size} texts", all.size > 4)
            assertEquals(listOf<CssTextShadow?>(shadow), all.distinct())
        }
    }

    @Test
    fun aCardWithoutOneHasNothingOfIt() {
        for (card in listOf(markdown("ha-card { color: red; }"), weather("ha-card { padding: 4px; }"), markdown("ha-card { text-shadow: none; }"))) {
            assertEquals(listOf<CssTextShadow?>(null), shadows(card).distinct())
            for (t in texts(card)) {
                assertEquals(0f, t.shadowRadius, 0f)
                assertEquals(View.LAYER_TYPE_NONE, t.layerType)
            }
        }
    }

    @Test
    fun aChangedStyleTakesItAwayAndBack() {
        val card = weather("ha-card { text-shadow: 0 0 4px #000; }")
        val first = texts(card).filterIsInstance<CastingText>().map { it.cast }
        first.forEach { assertNotNull(it) }
        // A state that changes nothing about it leaves each as it is: nothing is made again on a tick.
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 15.2, "temperature_unit" to "°C", "supported_features" to 1)))
        ShadowLooper.idleMainLooper()
        texts(card).filterIsInstance<CastingText>().zip(first).forEach { (now, was) -> assertSame(was, now.cast) }
        val plain = config(JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home"), "ha-card { text-shadow: none; }")
        card.applyCardMod(plain)
        assertEquals(listOf<CssTextShadow?>(null), shadows(card).distinct())
        assertTrue(texts(card).all { it.shadowRadius == 0f })
        card.applyCardMod(config(JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home"), "ha-card { text-shadow: 2px 2px red; }"))
        assertEquals(listOf<CssTextShadow?>(CssTextShadow(2f, 2f, 0f, Color.RED)), shadows(card).distinct())
    }

    /** CSS's Gaussian has half the blur as its sigma, device px. Android's own, by its version ([TextCast.blurRadius]). */
    @Test
    fun theBlurIsCsssAtEveryDensityAndOnOldAndroidToo() {
        for (dp in listOf(1f, 1.33125f, 1.5f, 2f, 2.625f)) for (blur in listOf(2f, 4f, 8f, 16f)) {
            val sigma = blur * dp / 2
            assertEquals("Android 9 on, $blur px at $dp", sigma, 0.57735f * TextCast.blurRadius(blur * dp, skia = true) + 0.5f, 0.001f)
            val radius = TextCast.blurRadius(blur * dp, skia = false)
            assertTrue("$radius", radius in 1f..25f && radius % 1f == 0f)
            if (radius == 25f) continue
            val long = 0.4f * radius + 0.6f
            val short = 0.3f * radius + 0.6f
            assertTrue("Android 6 to 8, $blur px at $dp: $short to $long for $sigma", short <= sigma + 0.21f && long >= sigma - 0.21f)
            assertTrue("$short to $long for $sigma", long < 1.25f * sigma && short > 0.75f * sigma)
        }
    }

    /**
     * What's drawn at every panel's density: a shadow of its own color, moved as far as it's told, whose softness is CSS's. A
     * Gaussian adds its sigma squared to the variance of what it blurs, so the rows of the letters and of their shadow tell it.
     */
    @Test
    fun itIsDrawnWhereItsOffsetPutsItWithHalfItsBlurAsSigma() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w600dp-h600dp-${dpi}dpi")
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val dp = screen.get().resources.displayMetrics.density
            for ((css, blur) in listOf("0 60px #f00" to 0f, "0 60px 4px #f00" to 4f, "0 60px 8px #f00" to 8f)) {
                val what = "$dpi dpi, $css"
                val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "HHHH"), "ha-card { color: #00f; text-shadow: $css; }")
                val card = MarkdownCardView(testContext(screen.get(), store), c).apply { applyCardMod(c) }
                screen.get().setContentView(card, ViewGroup.LayoutParams((200 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                ShadowLooper.idleMainLooper()
                val bitmap = Bitmap.createBitmap(card.width, card.height + (100 * dp).toInt(), Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
                val half = card.height / 2 + (30 * dp).toInt()
                fun rows(range: IntRange) = range.map { y -> (0 until bitmap.width).sumOf { x -> Color.alpha(bitmap.getPixel(x, y)) }.toDouble() }
                fun mean(r: List<Double>) = r.withIndex().sumOf { (y, a) -> y * a } / r.sum()
                fun variance(r: List<Double>) = mean(r).let { m -> r.withIndex().sumOf { (y, a) -> (y - m) * (y - m) * a } / r.sum() }
                val text = rows(0 until half)
                val shadow = rows(half until bitmap.height)
                assertEquals(what, 60.0 * dp, mean(shadow) + half - mean(text), 1.0)
                val sigma = Math.sqrt((variance(shadow) - variance(text)).coerceAtLeast(0.0))
                assertEquals("$what: sigma", blur * dp / 2.0, sigma, if (blur == 0f) 0.5 else 0.1 * blur * dp / 2 + 0.15)
                val x = (0 until bitmap.width).maxBy { Color.alpha(bitmap.getPixel(it, half + mean(shadow).toInt())) }
                bitmap.getPixel(x, half + mean(shadow).toInt()).let { assertTrue("$what: its own color", Color.red(it) > 200 && Color.blue(it) < 40) }
            }
            screen.pause().stop().destroy()
        }
    }

    /** A comma list: the first lies on top, each is whole and in its own place with its own softness, and the letters are as without any. */
    @Test
    fun aListIsDrawnInCsssOrderAtEveryDensity() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w600dp-h600dp-${dpi}dpi")
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val dp = screen.get().resources.displayMetrics.density
            fun draw(css: String, content: String = "HHHH"): Pair<Bitmap, Int> {
                val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", content), "ha-card { color: #00f; text-shadow: $css; }")
                val card = MarkdownCardView(testContext(screen.get(), store), c).apply { applyCardMod(c) }
                screen.get().setContentView(card, ViewGroup.LayoutParams((200 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                ShadowLooper.idleMainLooper()
                return drawn(card, (220 * dp).toInt()) to card.height
            }
            val (plain, height) = draw("none")
            /** The middle and the variance of the ink in [rows], of the left or the right half: no shadow's reaches another's. */
            fun Bitmap.spread(rows: IntRange, right: Boolean = false): Pair<Double, Double> {
                val columns = (78 * dp).toInt().let { if (right) it until width else 0 until it }
                val sums = rows.map { y -> y to columns.sumOf { Color.alpha(getPixel(it, y)) }.toDouble() }
                val all = sums.sumOf { it.second }
                val mean = sums.sumOf { (y, a) -> y * a } / all
                return mean to sums.sumOf { (y, a) -> (y - mean) * (y - mean) * a } / all
            }
            val (middle, own) = plain.spread(0 until height)
            // A blurred one first and last: Android draws the first with the text, the last is drawn by itself.
            for (css in listOf("0 50px 4px #f00, 0 100px #f00, 90px 75px 8px #f00", "0 50px 4px #f00, 0 100px 0 #f00, 90px 75px 8px #f00, 0 0 9px transparent")) {
                val (list, _) = draw(css)
                for ((at, blur, right) in listOf(Triple(50, 4f, false), Triple(100, 0f, false), Triple(75, 8f, true))) {
                    val around = (middle + at * dp).toInt().let { it - (24 * dp).toInt()..it + (24 * dp).toInt() }
                    val (mean, variance) = list.spread(around, right)
                    assertEquals("$dpi dpi, $css: place of $at", at * dp.toDouble(), mean - middle, 1.0)
                    val sigma = Math.sqrt((variance - own).coerceAtLeast(0.0))
                    assertEquals("$dpi dpi, $css: softness of $at", blur * dp / 2.0, sigma, if (blur == 0f) 0.5 else 0.1 * blur * dp / 2 + 0.2)
                }
                for (y in 0 until height) for (x in 0 until plain.width) assertEquals("$dpi dpi: the letters, $x $y", plain.getPixel(x, y), list.getPixel(x, y))
            }
            for ((css, top) in listOf("0 70px #f00, 0 70px #0f0" to Color.RED, "0 70px #0f0, 0 70px #f00" to Color.GREEN, "0 70px #f00, 0 70px 1px #0f0" to Color.RED)) {
                // The stems of a heading, in the color on top. Only their edges let some of the other through.
                val inked = draw(css, "# HHHH").first.let { it.solid((70 * dp).toInt() until it.height, 250) }
                assertTrue("$dpi dpi, $css: ${inked.size}", inked.size > 20 && inked.count { it == top } > 0.6 * inked.size)
                assertEquals("$dpi dpi, $css: none in the other", 0, inked.count { it == if (top == Color.RED) Color.GREEN else Color.RED })
            }
            screen.pause().stop().destroy()
        }
    }

    /** Four sharp black shadows are the outline people made of four black copies of the card (#5427). */
    @Test
    fun anOutlineIsWhatFourBlackCopiesWere() {
        fun card(color: String, shadow: String = "none"): View {
            val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "# 21:47\n\nDinner **at** eight"), "ha-card { color: $color; --primary-text-color: $color; text-shadow: $shadow; }")
            return show(MarkdownCardView(testContext(activity, store), c), c)
        }
        val px = activity.resources.displayMetrics.density
        fun on(bright: View, paint: (Canvas) -> Unit) = Bitmap.createBitmap(bright.width, bright.height, Bitmap.Config.ARGB_8888).also { paint(Canvas(it).apply { drawColor(Color.rgb(216, 228, 234)) }) }
        val black = card("#000")
        val copies = on(black) { c ->
            for ((x, y) in listOf(0f to -px, 0f to px, -px to 0f, px to 0f)) { c.save(); c.translate(x, y); black.draw(c); c.restore() }
            card("#fff").draw(c)
        }
        val outlined = card("#fff", "1px 0 #000, -1px 0 #000, 0 1px #000, 0 -1px #000")
        val ours = on(outlined) { outlined.draw(it) }
        var off = 0L
        var dark = 0
        for (y in 0 until ours.height) for (x in 0 until ours.width) {
            off += abs(Color.red(ours.getPixel(x, y)) - Color.red(copies.getPixel(x, y)))
            if (Color.red(copies.getPixel(x, y)) < 60) dark++
        }
        assertTrue("$dark dark", dark > 300)
        assertTrue("$off off over $dark dark pixels", off < 4L * dark)
    }

    /** With a list, a box behind the text is drawn once, under all of them, and a link's line has each of them. */
    @Test
    fun aListLeavesBoxesAndLinesAsTheyAre() {
        fun box(shadow: String) = config(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", "`HHHH`"),
            "ha-card { color: transparent; $shadow }", "ha-markdown-element code { background: rgba(0, 0, 255, 0.6); }",
        ).let { drawn(show(MarkdownCardView(testContext(activity, store), it), it), 0) }
        fun Bitmap.blue() = (0 until height).flatMap { y -> (0 until width).map { getPixel(it, y) } }.filter { Color.blue(it) > 200 && Color.red(it) < 20 }
        fun List<Int>.shade() = groupingBy { Color.alpha(it) }.eachCount().maxBy { it.value }.key
        val plain = box("").blue()
        for (css in listOf("80px 20px #ffc107, 100px 0 #ffc107", "80px 0 2px #ffc107, 100px 0 2px #ffc107", "80px 0 #ffc107, 100px 0 2px #ffc107", "80px 0 2px #ffc107, 100px 20px #ffc107")) {
            val under = box("text-shadow: $css;").blue()
            assertEquals("$css: once", plain.shade(), under.shade())
            // The letters over a blurred shadow drawn by itself are one part in 255.
            fun List<Int>.even() = count { abs(Color.alpha(it) - plain.shade()) <= 2 }
            assertEquals("$css: all of it", plain.even(), under.even())
        }
        val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "[nnnn](/lovelace/0)"), "ha-card { --primary-color: #00f; text-shadow: 0 50px #f00, 0 100px 2px #f00; }")
        val card = show(MarkdownCardView(testContext(activity, store), c), c)
        val link = drawn(card, 250)
        val dp = activity.resources.displayMetrics.density
        fun lowest(rows: IntRange, strength: Int) = rows.last { y -> (0 until link.width).count { Color.alpha(link.getPixel(it, y)) > strength } > 12 * dp }
        val line = lowest(0 until card.height, 200)
        assertEquals("the sharp one's", line + 50 * dp, lowest((50 * dp).toInt() until (50 * dp).toInt() + card.height, 200).toFloat(), 1f)
        assertEquals("the blurred one's", line + 100 * dp, lowest((100 * dp).toInt() until (100 * dp).toInt() + card.height, 60).toFloat(), 2.5f)
    }

    /** Drawn again, and after a list gave way to one shadow or none, nothing of the others is left. */
    @Test
    fun aListLeavesNothingBehind() {
        fun styled(css: String) = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "HH **HH** [HH](/lovelace/0)\n\n- HH"), "ha-card { color: #fff; text-shadow: $css; }")
        for (after in listOf("0 0 4px #000", "1px 1px #000", "none")) {
            val fresh = styled(after).let { drawn(show(MarkdownCardView(testContext(activity, store), it), it)) }
            val list = styled("0 0 4px #000, 2px 2px #f00, 0 0 8px #0f0")
            val card = show(MarkdownCardView(testContext(activity, store), list), list)
            assertTrue("drawn twice", drawn(card).sameAs(drawn(card)))
            card.applyCardMod(styled(after))
            ShadowLooper.idleMainLooper()
            assertTrue("then $after", fresh.sameAs(drawn(card)))
        }
    }

    /** A sharp shadow with an alpha has it under a link's line and a list's bullet too, alone and in a list. */
    @Test
    fun aSeeThroughShadowIsAsSeeThroughUnderLinesAndBullets() {
        for (css in listOf("0 60px rgba(255, 0, 0, 0.25)", "0 60px rgba(255, 0, 0, 0.25), 90px 0 2px #0f0", "90px 0 2px #0f0, 0 60px rgba(255, 0, 0, 0.25)")) {
            for (content in listOf("[nnnn](/lovelace/0)", "- &nbsp;")) {
                val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", content), "ha-card { color: #00f; --primary-color: #00f; text-shadow: $css; }")
                val card = show(MarkdownCardView(testContext(activity, store), c), c)
                val red = drawn(card, 200).let { it.solid(card.height until it.height, 0) }.filter { Color.red(it) > 200 && Color.green(it) < 40 }.map(Color::alpha)
                assertTrue("$css, $content: ${red.size}", red.size > 10)
                assertEquals("$css, $content", 64f, red.max().toFloat(), 3f)
            }
        }
    }

    /** A text that fails while a shadow is drawn leaves its paint and the canvas as they were. */
    @Test
    fun aFailedPassLeavesNothingBehind() {
        var failAt = -1
        var draws = 0
        val view = object : CastingText(activity) {
            override fun onDraw(canvas: Canvas) { if (draws++ == failAt) error("drawn badly") else super.onDraw(canvas) }
        }
        view.apply { text = "HHHH"; alpha = 0.5f }
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        TextCast.set(view, CssTextShadow.read("0 0 4px #000, 1px 1px #f00, 0 0 8px #0f0", 14f), 1f)
        fun paint() = view.paint.run { listOf(shadowLayerRadius, shadowLayerDx, shadowLayerColor, colorFilter) }
        val before = paint()
        // Each of the two drawn by themselves, then the text with the top one.
        for (at in 0..2) {
            failAt = at
            draws = 0
            val canvas = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
            val saves = canvas.saveCount
            assertEquals("$at", "drawn badly", runCatching { view.draw(canvas) }.exceptionOrNull()?.message)
            assertEquals("$at: the canvas", saves, canvas.saveCount)
            assertEquals("$at: the paint", before, paint())
            assertEquals("$at: no pass", false, TextCast.casting)
        }
    }

    /** `overflow: hidden` with no padding, as the weather card's strip has it: the box cuts each shadow, the top blurred one too. */
    @Test
    fun aBoxThatCutsItsTextCutsEveryShadowAlike() {
        for (css in listOf("0 0 12px #f00", "0 0 12px #f00, 0 0 12px #f00", "9px 9px #f00, 0 0 12px #f00", "0 0 12px #f00, -9px -9px #f00")) {
            val view = GeckoCutText(activity).apply { text = "60%"; setTextColor(Color.BLUE); maxLines = 1 }
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            activity.setContentView(FrameLayout(activity).apply { clipChildren = false; addView(view, FrameLayout.LayoutParams(wrap, wrap)) })
            ShadowLooper.idleMainLooper()
            TextCast.set(view, CssTextShadow.read(css, 14f), 1f)
            val bitmap = Bitmap.createBitmap(view.width + 80, view.height + 80, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap).apply { translate(40f, 40f) })
            val box = android.graphics.Rect(40, 40, 40 + view.width, 40 + view.height)
            val inked = (0 until bitmap.height).flatMap { y -> (0 until bitmap.width).filter { x -> Color.alpha(bitmap.getPixel(x, y)) > 0 }.map { x -> x to y } }
            val (inside, past) = inked.partition { (x, y) -> box.contains(x, y) }
            assertTrue("$css: ${inside.size}", inside.size > 50)
            assertEquals("$css: past the box", 0, past.size)
        }
    }

    /** What the checkers take is drawn in every text size: an `em` too far in a larger one stops at the most, and takes no other with it. */
    @Test
    fun aLargerTextKeepsTheWholeList() {
        val css = "7em 0 2em #f00, 1px 1px #000"
        val under = CssTextShadow(1f, 1f, 0f, Color.BLACK)
        assertEquals(CssTextShadow(98f, 0f, 28f, Color.RED, under), CssTextShadow.read(css, 14f))
        assertEquals(CssTextShadow(100f, 0f, 56f, Color.RED, under), CssTextShadow.read(css, 28f))
        assertNull("the checkers' answer, whatever the size", CssTextShadow.read("8em 0 #f00, 1px 1px #000", 10f))
    }

    private fun mod(css: String) = ThemeResolver.cardStyleForLayout(JSONObject().put("card_mod", JSONObject().put("style", "ha-card { $css }")), emptyMap())

    /** The hourly strip scrolls, so it still cuts at its edges; a see-through row fades each text with its shadow as one. All of it goes with the shadow. */
    @Test
    fun whatHoldsAShadowedTextLetsItOutAndIsAsBeforeWithoutIt() {
        val text = CastingText(activity).apply { text = "60%"; alpha = 0.5f }
        val icon = View(activity)
        val row = LinearLayout(activity).apply { alpha = 0.6f; addView(text); addView(icon) }
        val strip = HorizontalScrollView(activity).apply { addView(row) }
        val card = LinearLayout(activity).apply { addView(strip) }
        val views = listOf<View>(card, strip, row, text, icon)
        fun state() = views.map { v -> listOf(v.alpha, v.clipToOutline, v.outlineProvider, (v as? ViewGroup)?.clipChildren, (v as? ViewGroup)?.clipToPadding) }
        val before = state()
        val cast = CardCast({ card }, 1f)
        repeat(2) {
            cast.take(mod("text-shadow: 0 0 4px #000;"))
            cast.renew("a", "b")
            cast.renew("a", "b")
            assertTrue(strip.clipToOutline && !card.clipChildren && !row.clipChildren)
            assertEquals(listOf(1f, 1f, 0.6f), listOf(row.alpha, text.alpha, icon.alpha))
            assertEquals(0.3f, text.cast!!.opacity, 0.001f)
            cast.take(mod("color: red;"))
            assertNull(text.cast)
            assertEquals(before, state())
        }
    }

    /** `0 0 4px transparent` is no shadow: nothing in the card changes for it. */
    @Test
    fun aShadowNobodySeesIsNone() {
        assertNull(mod("text-shadow: 0 0 4px transparent;").textShadow)
        assertEquals(listOf<CssTextShadow?>(null), shadows(weather("ha-card { text-shadow: 0 0 4px rgba(0, 0, 0, 0); }")).distinct())
    }

    /** A bold word, an italic one, a link and its underline are runs of their own: each has the shadow's color in the shadow and its own above it. */
    @Test
    fun everyRunOfALineIsInASharpShadow() {
        val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "HH **HH** *HH* [HH](/lovelace/0)"), "ha-card { color: #00f; --primary-color: #00f; text-shadow: 0 60px #f00; }")
        val card = show(MarkdownCardView(testContext(activity, store), c), c)
        val bitmap = Bitmap.createBitmap(card.width, card.height + 150, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
        val moved = (60 * activity.resources.displayMetrics.density).toInt()
        fun solid(rows: IntRange) = rows.flatMap { y -> (0 until bitmap.width).map { x -> x to bitmap.getPixel(x, y) } }.filter { Color.alpha(it.second) > 200 }
        val text = solid(0 until moved)
        val shadow = solid(moved until bitmap.height)
        assertEquals("the letters", emptyList<Int>(), text.filter { Color.blue(it.second) < 200 || Color.red(it.second) > 40 }.map { it.first })
        assertEquals("their shadow", emptyList<Int>(), shadow.filter { Color.red(it.second) < 200 || Color.blue(it.second) > 40 }.map { it.first })
        assertEquals("as wide as the line", text.maxOf { it.first }.toFloat(), shadow.maxOf { it.first }.toFloat(), 1f)
    }

    private fun drawn(view: View, below: Int = 150) =
        Bitmap.createBitmap(view.width, view.height + below, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private fun Bitmap.solid(rows: IntRange, alpha: Int = 200) =
        rows.flatMap { y -> (0 until width).map { x -> getPixel(x, y) } }.filter { Color.alpha(it) > alpha }

    /** What isn't text casts none: a task's checkbox, a word's background and an icon are drawn once, in their place, and only letters in the shadow. */
    @Test
    fun aSharpShadowMovesOnlyLetters() {
        val c = config(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", "- [x] HH *HH* `HH` <ha-icon icon='mdi:lamp'></ha-icon>"),
            "ha-card { color: #00f; text-shadow: 0 60px #f00; }", "ha-markdown-element em { background: #0f0; }",
        )
        val card = show(MarkdownCardView(testContext(activity, store), c), c)
        val moved = (60 * activity.resources.displayMetrics.density).toInt()
        val bitmap = drawn(card)
        val own = bitmap.solid(0 until moved)
        assertTrue("the background", own.count { Color.green(it) > 200 && Color.blue(it) < 60 } > 50)
        assertTrue("the checkbox", own.count { Color.red(it) in 40..200 && abs(Color.red(it) - Color.green(it)) < 8 } > 20)
        val shadow = bitmap.solid(moved until bitmap.height)
        assertTrue("letters", shadow.size > 50)
        assertEquals("only in the shadow's color", emptyList<String>(), shadow.filter { Color.red(it) < 200 || Color.green(it) > 40 || Color.blue(it) > 40 }.map(Integer::toHexString).distinct())
    }

    /** An inline `code` box lies under its text's shadow, in its place whatever the offset, and is drawn once. */
    @Test
    fun aSharpShadowLiesOnTheBoxBehindTheText() {
        fun card(shadow: String) = config(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", "`HHHH`"),
            "ha-card { color: transparent; $shadow }", "ha-markdown-element code { background: rgba(0, 0, 255, 0.6); }",
        ).let { drawn(show(MarkdownCardView(testContext(activity, store), it), it), 0) }
        fun Bitmap.box() = (0 until height).flatMap { y -> (0 until width).filter { x -> getPixel(x, y).let { Color.blue(it) > 200 && Color.red(it) < 20 } }.map { x -> Triple(x, y, Color.alpha(getPixel(x, y))) } }
        val plain = card("").box()
        assertTrue("${plain.size}", plain.size > 200)
        val on = card("text-shadow: 0 0 0 #ffc107;")
        assertTrue("letters on the box", on.solid(0 until on.height).count { Color.red(it) > 200 && Color.green(it) > 150 } > 20)
        fun shade(box: List<Triple<Int, Int, Int>>) = box.groupingBy { it.third }.eachCount().maxBy { it.value }.key
        assertEquals("the box is drawn once", shade(plain), shade(on.box()))
        assertEquals("the box stays in its place", plain, card("text-shadow: 90px 20px 0 #ffc107;").box())
    }

    /** A shadow's alpha is its own, sharp or blurred: `color: transparent` with a shadow is how people color an emoji. */
    @Test
    fun aSeeThroughTextHasItsWholeShadow() {
        fun strongest(json: JSONObject, css: String, inner: String? = null, letters: Boolean = false): Int {
            val c = config(json.put("type", "markdown").put("text_only", true), css, inner)
            val card = show(MarkdownCardView(testContext(activity, store), c), c)
            val moved = (60 * activity.resources.displayMetrics.density).toInt()
            val bitmap = drawn(card)
            assertEquals("letters, $css", letters, bitmap.solid(0 until moved, 20).isNotEmpty())
            return bitmap.solid(moved until bitmap.height, 0).maxOfOrNull { if (Color.red(it) > 200 && Color.blue(it) < 60) Color.alpha(it) else 0 } ?: 0
        }
        fun words(text: String = "HHHH") = JSONObject().put("content", text)
        assertTrue("sharp", strongest(words(), "ha-card { color: transparent; text-shadow: 0 60px 0 #ffc107; }") > 240)
        assertTrue("a run of its own", strongest(words("*HHHH*"), "ha-card { color: #00f; text-shadow: 0 60px 0 #ffc107; }", "ha-markdown-element em { color: transparent; }") > 240)
        val solid = strongest(words("*HHHH*"), "ha-card { color: #00f; text-shadow: 0 60px 4px #ffc107; }", letters = true)
        assertTrue("$solid", solid > 60)
        assertEquals("blurred", solid.toFloat(), strongest(words("*HHHH*"), "ha-card { color: transparent; text-shadow: 0 60px 4px #ffc107; }").toFloat(), 3f)
        assertEquals("a blurred run of its own", solid.toFloat(), strongest(words("*HHHH*"), "ha-card { color: #00f; text-shadow: 0 60px 4px #ffc107; }", "ha-markdown-element em { color: transparent; }").toFloat(), 3f)
    }

    /** A see-through underline is as see-through with a blurred shadow as without. */
    @Test
    fun anUnderlineIsDrawnOnceOverItsShadow() {
        fun line(shadow: String): Int {
            val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "[nnnn](/lovelace/0)"), "ha-card { --primary-color: rgba(0, 0, 255, 0.4); $shadow }")
            val card = show(MarkdownCardView(testContext(activity, store), c), c)
            val text = texts(card).first { "nnnn" in it.text.toString() }
            val bitmap = drawn(text, 0)
            // The underline is the lowest ink of "nnnn".
            fun blue(y: Int) = (0 until bitmap.width).map { bitmap.getPixel(it, y) }.filter { Color.blue(it) > 200 && Color.red(it) < 40 }.maxOfOrNull { Color.alpha(it) } ?: 0
            return blue((text.height - 1 downTo 0).first { blue(it) > 60 })
        }
        val plain = line("")
        assertTrue("$plain", plain in 90..115)
        // Far to the side, so it isn't under the line.
        assertEquals(plain.toFloat(), line("text-shadow: 90px 0 2px #f00;").toFloat(), 3f)
    }

    /** A text its box cuts in CSS (`overflow: hidden`) has its shadow cut there too, sharp or blurred; one that isn't cut keeps all of it. */
    @Test
    fun aCutTextCutsItsShadowAndAFreeOneDoesnt() {
        val dp = activity.resources.displayMetrics.density
        fun past(view: CastingText, css: String): Boolean {
            view.apply { text = "HHHH"; setTextColor(Color.BLUE); setSingleLine() }
            activity.setContentView(FrameLayout(activity).apply { addView(view, 200, ViewGroup.LayoutParams.WRAP_CONTENT) })
            ShadowLooper.idleMainLooper()
            TextCast.set(view, CssTextShadow.read(css, 14f), dp)
            val bitmap = Bitmap.createBitmap(500, view.height + 100, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap).apply { translate(100f, 50f) })
            return (0 until bitmap.height).any { y -> (0 until 100).any { x -> Color.alpha(bitmap.getPixel(x, y)) > 8 } }
        }
        for (css in listOf("-20px 0 #f00", "0 0 24px #f00")) {
            assertEquals("cut, $css", false, past(GeckoCutText(activity).apply { inkPast = 3 }, css))
            assertEquals("free, $css", true, past(InkText(activity).apply { inkPast = INK_FREE }, css))
        }
    }

    /** With a forecast, the hourly strip and the list are made again under the shadow. The strip is kept while the forecast is empty, and is as before if the shadow goes meanwhile. */
    @Test
    fun aForecastThatComesAndGoesKeepsAndLosesTheShadow() {
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 14.2, "temperature_unit" to "°C", "supported_features" to 3)))
        store.putLocal(EntityState("sun.sun", "above_horizon", emptyMap()))
        var hours: ((JSONArray) -> Unit)? = null
        fun forecast(from: Double) = JSONArray().apply {
            for (h in 0 until 12) put(JSONObject().put("datetime", "2026-11-12T%02d:00:00+00:00".format(11 + h)).put("condition", "rainy").put("temperature", from + h).put("templow", from).put("precipitation_probability", 10 + h))
        }
        val session = testSession(
            store = store, now = { 1_794_478_080_000L },
            subscribeWs = { req, onEvent, _ ->
                val push = { list: JSONArray -> onEvent(JSONObject().put("forecast", list)) }
                if (req.optString("forecast_type") == "hourly") hours = push
                push(forecast(10.0)); {}
            },
        )
        fun styled(css: String) = config(JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home"), css)
        fun push(list: JSONArray) { hours!!(list); repeat(3) { ShadowLooper.idleMainLooper() } }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
        val with = "ha-card { text-shadow: 0 0 4px #000; }"
        val without = "ha-card { padding: 4px; }"
        val card = show(ClockWeatherCardView(testContext(activity, store, session = session), styled(without)), styled(without))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val strip = all(card).filterIsInstance<HorizontalScrollView>().single()
        fun state() = all(strip).take(2).map { listOf(it.clipToOutline, (it as ViewGroup).clipChildren, it.clipToPadding, it.alpha) }
        val before = state()
        val shadow = CssTextShadow(0f, 0f, 4f, Color.BLACK)
        card.applyCardMod(styled(with))
        assertTrue("${texts(strip).size} texts in the strip", texts(strip).size > 10)
        assertEquals(listOf<CssTextShadow?>(shadow), shadows(card).distinct())
        push(forecast(20.0))
        assertEquals("made again", listOf<CssTextShadow?>(shadow), shadows(card).distinct())
        assertTrue(strip.clipToOutline)
        push(JSONArray())
        assertNull("no forecast, no strip", strip.parent)
        card.applyCardMod(styled(without))
        push(forecast(10.0))
        assertNotNull(strip.parent)
        assertEquals("as before the shadow", before, state())
        assertEquals(listOf<CssTextShadow?>(null), shadows(card).distinct())
        card.applyCardMod(styled(with))
        assertEquals("and back", listOf<CssTextShadow?>(shadow), shadows(card).distinct())
    }

    /** A line that's cut at its own box shows no more letters for having a shadow. */
    @Test
    fun aLineCutAtItsBoxStaysCut() {
        for (css in listOf("0 0 24px #f00", "30px 0 #f00")) {
            val line = MdLineText(activity, noWrap = true, ellipsis = false, clampLines = 0, clips = true).apply { text = "HHHHHHHHHHHHHHHHHHHH"; setTextColor(Color.BLUE) }
            activity.setContentView(FrameLayout(activity).apply { clipChildren = false; addView(line, 100, ViewGroup.LayoutParams.WRAP_CONTENT) })
            ShadowLooper.idleMainLooper()
            TextCast.set(line, CssTextShadow.read(css, 14f), activity.resources.displayMetrics.density)
            val bitmap = Bitmap.createBitmap(300, line.height, Bitmap.Config.ARGB_8888).also { line.draw(Canvas(it)) }
            assertEquals(css, 0, (0 until bitmap.height).sumOf { y -> (100 until 300).count { x -> Color.alpha(bitmap.getPixel(x, y)) > 0 } })
        }
    }
}

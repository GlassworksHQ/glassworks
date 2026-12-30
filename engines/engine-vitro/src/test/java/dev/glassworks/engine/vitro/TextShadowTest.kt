/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssTextShadow
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CastingText
import dev.glassworks.engine.vitro.ui.TextCast
import dev.glassworks.engine.vitro.ui.TextShadowSpan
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
    fun aTextsOwnWins() {
        val card = markdown(
            "ha-card { text-shadow: 0 0 4px #000; }",
            "ha-markdown-element h2 { text-shadow: 1px 2px red; } ha-markdown-element a { text-shadow: none; } ha-markdown-element td { text-shadow: none; }",
        )
        fun of(text: String) = texts(card).single { text in it.text }
        assertEquals(CssTextShadow(1f, 2f, 0f, Color.RED), (of("Evening") as CastingText).cast?.shadow)
        assertNull((of("C") as CastingText).cast)
        val line = of("Plain")
        assertEquals(4f, (line as CastingText).cast!!.shadow.blur, 0f)
        val spans = (line.text as Spanned).let { s -> s.getSpans(0, s.length, TextShadowSpan::class.java).map { s.subSequence(s.getSpanStart(it), s.getSpanEnd(it)).toString() } }
        assertEquals("only the link's run differs", listOf("a link"), spans)
    }

    @Test
    fun aCardWithoutOneHasNothingOfIt() {
        for (card in listOf(markdown("ha-card { color: red; }"), weather("ha-card { padding: 4px; }"), markdown("ha-card { text-shadow: none; }"))) {
            assertEquals(listOf<CssTextShadow?>(null), shadows(card).distinct())
            for (t in texts(card)) {
                assertEquals(0f, t.shadowRadius, 0f)
                (t.text as? Spanned)?.let { assertEquals(0, it.getSpans(0, it.length, TextShadowSpan::class.java).size) }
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

    /** What's drawn at every panel's density: the shadow's own color, moved as far as it's told and as soft as CSS blurs it. */
    @Test
    fun itIsDrawnWhereItsOffsetPutsItAsSoftAsItsBlur() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w600dp-h600dp-${dpi}dpi")
            val screen = Robolectric.buildActivity(Activity::class.java).setup()
            val dp = screen.get().resources.displayMetrics.density
            for ((css, blur) in listOf("0 40px #f00" to 0f, "0 40px 8px #f00" to 8f)) {
                val what = "$dpi dpi, $css"
                val c = config(JSONObject().put("type", "markdown").put("text_only", true).put("content", "HHHH"), "ha-card { color: #00f; text-shadow: $css; }")
                val card = MarkdownCardView(testContext(screen.get(), store), c).apply { applyCardMod(c) }
                screen.get().setContentView(card, ViewGroup.LayoutParams((200 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                ShadowLooper.idleMainLooper()
                val bitmap = Bitmap.createBitmap(card.width, card.height + (60 * dp).toInt(), Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
                fun rows(of: (Int) -> Boolean) = (0 until bitmap.height).filter { y -> (0 until bitmap.width).any { x -> of(bitmap.getPixel(x, y)) } }
                val text = rows { Color.blue(it) > 200 && Color.red(it) < 60 }
                val shadow = rows { Color.alpha(it) > 5 && Color.red(it) > 200 && Color.blue(it) < 60 }
                assertTrue("$what: text $text, shadow $shadow", text.isNotEmpty() && shadow.isNotEmpty())
                assertEquals(what, 40.0 * dp, (shadow.first() + shadow.last() - text.first() - text.last()) / 2.0, 1.5)
                // A blur of 8 px spreads each edge by about as much: two of the Gaussian's sigmas of 4.
                val spread = ((shadow.last() - shadow.first()) - (text.last() - text.first())) / 2.0 / dp
                assertEquals("$what: each edge $spread px softer", blur.toDouble(), spread, if (blur == 0f) 0.8 else 3.0)
            }
            screen.pause().stop().destroy()
        }
    }
}

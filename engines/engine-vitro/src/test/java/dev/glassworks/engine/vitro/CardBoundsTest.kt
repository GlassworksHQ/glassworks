/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdSvg
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.annotation.Config

/**
 * Values a dashboard or a state can hold that used to crash a card's draw or grow a cache for good: a slider narrower
 * than its indicator, an SVG picture whose `width` is `NaN` or `1e30`, and icon names no catalog has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardBoundsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun draw(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(maxOf(1, w), maxOf(1, h), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
    }

    // ---- HaHorizontalSliderView: Mushroom's gradient indicator

    @Test fun aGradientSliderNarrowerThanItsIndicatorDraws() {
        val dp = activity.resources.displayMetrics.density
        // The indicator is 4 dp wide and kept inside the track: a track under 8 dp has no room for it.
        for (w in listOf(1, (4 * dp).toInt(), (8 * dp).toInt() - 1, (8 * dp).toInt(), 300)) {
            val slider = HaHorizontalSliderView(context(), 0xFF2196F3.toInt()) {}
            slider.mushroom = true
            slider.trackGradient = intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt())
            slider.setValue(0.5f, active = true)
            val thrown = runCatching { draw(slider, w, 42) }.exceptionOrNull()
            assertNull("width $w: $thrown", thrown)
        }
    }

    // ---- MdSvg: the picture's own width and height

    private fun dataUri(svg: String) = "data:image/svg+xml," + java.net.URLEncoder.encode(svg, "UTF-8").replace("+", "%20")

    private fun svg(width: String, height: String = "20") =
        "<svg xmlns='http://www.w3.org/2000/svg' width='$width' height='$height' viewBox='0 0 20 20'><rect width='20' height='20' fill='red'/></svg>"

    @Test fun anSvgsSizeIsKeptOnlyWhenItsAFinitePositiveLength() {
        for (bad in listOf("NaN", "Infinity", "-Infinity", "-5", "0", "1e40")) {
            val parsed = MdSvg.fromDataUri(dataUri(svg(bad, bad)))
            assertNotNull(bad, parsed)
            assertNull("width $bad", parsed!!.intrinsicWidth)
            assertNull("height $bad", parsed.intrinsicHeight)
        }
        // A huge one is capped: a picture can't be wider than any view will ever be.
        val huge = MdSvg.fromDataUri(dataUri(svg("1e30")))!!
        val w = huge.intrinsicWidth
        assertNotNull(w)
        assertTrue("$w", w!!.isFinite() && w > 0f && w <= 16_384f)
        assertEquals(20f, MdSvg.fromDataUri(dataUri(svg("64")))!!.intrinsicHeight!!, 0f)
        assertEquals(64f, MdSvg.fromDataUri(dataUri(svg("64")))!!.intrinsicWidth!!, 0f)
    }

    @Test fun aMarkdownCardShowsAnSvgWhoseWidthIsNaNOrHuge() {
        val dp = activity.resources.displayMetrics.density
        for ((width, height) in listOf("NaN" to "20", "1e30" to "20", "Infinity" to "20", "20" to "NaN", "NaN" to "NaN")) {
            val src = dataUri(svg(width, height))
            for (content in listOf("<img src=\"$src\">", "a <img src=\"$src\"> b")) {
                val raw = JSONObject().put("type", "markdown").put("content", content)
                val thrown = runCatching {
                    val card = MarkdownCardView(context(), LovelaceParser.parseCard(raw))
                    card.measure(View.MeasureSpec.makeMeasureSpec((300 * dp).toInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                    assertNull("width $width in $content: the card failed", card.failure)
                    assertTrue("width $width: ${card.measuredHeight}", card.measuredHeight in 1..(2_000 * dp).toInt())
                    draw(card, card.measuredWidth, card.measuredHeight)
                    assertNull("width $width in $content: the card failed drawing", card.failure)
                }.exceptionOrNull()
                assertNull("width $width in $content: $thrown", thrown)
            }
        }
    }

    // ---- MdiIcons: the parsed-glyph cache

    @Suppress("UNCHECKED_CAST")
    private fun glyphCache(): Map<String, *> =
        MdiIcons::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(MdiIcons) as Map<String, *>

    @Test fun unknownIconNamesDontGrowTheGlyphCache() {
        MdiIcons.init(activity)
        MdiIcons.catalogSize()
        MdiIcons.pathFor("mdi:home")
        val before = glyphCache().size
        // A template can name a new icon on every state (`mdi:battery-{{ level }}`, a typo, a pasted name).
        val stand = (0 until 5_000).map { MdiIcons.pathFor("mdi:no-such-icon-$it") }
        assertEquals("unknown names were cached", before, glyphCache().size)
        // They share one path that draws nothing.
        assertTrue(stand.first().isEmpty)
        stand.forEach { assertSame(stand.first(), it) }
        // Known names still cache, and the cache stays bounded however many there are.
        assertSame(MdiIcons.pathFor("mdi:lightbulb"), MdiIcons.pathFor("mdi:lightbulb"))
    }

    @Test fun theGlyphCacheStaysBoundedHoweverManyGlyphsAreDrawn() {
        for (i in 0 until 5_000) {
            MdiIcons.register("bounds-test-$i", "M0 0 L24 24 L0 24 Z")
            MdiIcons.pathFor("bounds-test-$i")
        }
        assertTrue("${glyphCache().size} glyphs cached", glyphCache().size <= 2_048)
        // The newest is still there: a dashboard's own glyphs stay cached while it draws them.
        assertSame(MdiIcons.pathFor("bounds-test-4999"), MdiIcons.pathFor("bounds-test-4999"))
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.text.Layout
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Four places where the device run's text (and its card) came out other than HA's, each against HA's frontend source
 * (20261125.1) and the numbers the run measured on the emulator (API 29, density 1.5, GeckoView 159), at the S1's 1.5x:
 *
 *  - `w150/weather-current`: the condition's last glyph, past the card's edge in HA, was cut at the card's padding box.
 *  - `w150/m-glance-switch` ("P…"): Android kerns the "…" against the last kept letter, Gecko's marker is a run of its own.
 *  - `w150/m-entity-sensor-unknown` ("Unkno…"): the entity card's value keeps `margin-right: 4px` without a unit.
 *  - `w150/heading-badges-options` ("On"): the heading's badges fade out over their last 16 px where they overflow.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TextWidthsParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { NOW },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun leftIn(v: View, root: View): Int {
        var x = 0
        var c: View = v
        while (c !== root) { x += c.left; c = c.parent as View }
        return x
    }

    /** [card] [widthDp] wide in a root that, like the dashboard's grid and view, clips nothing. */
    private fun <T : View> show(card: T, widthDp: Int, heightDp: Int? = null): Pair<FrameLayout, T> {
        val root = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false }
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams((widthDp * dp).roundToInt(), heightDp?.let { (it * dp).roundToInt() } ?: ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return root to card
    }

    private fun draw(root: View): Bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))

    // ------------------------------------------------------------------ weather-current (#1177, #1192, #1128)

    @Test
    fun aWeatherConditionWiderThanItsCardIsDrawnPastTheCardsEdge() {
        // `very-very-narrow` (under 180 px): `.state` is wider than the 118 px the card leaves it, and HA's `ha-card`, its
        // `.content` and `.info` cut nothing at the card's edge. The device run: "Partly cloudy" ended 4.7 CSS px past the
        // 150 px card in GeckoView (HA box 137.97 px, x 16.7 to 154.7) and was cut at the card's padding box (1 device px
        // in) in Vitro, so the "y" lost its tail: ink width -3.9% against ±3%.
        put("weather.home", "partlycloudy", "temperature" to 12.2, "temperature_unit" to "°C", "friendly_name" to "Home")
        val card = WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false}""")))
        val (root, shown) = show(card, 150, 120)
        assertTrue(shown.contentSpills)
        assertFalse("nothing in the card cuts at its padding box", shown.clipToPadding)
        val condition = all(shown).filterIsInstance<TextView>().first { it.text.toString().startsWith("Partly") }
        val textRight = leftIn(condition, root) + condition.width
        assertTrue("the condition runs past the card ($textRight of ${shown.width} px)", textRight > shown.width + 2)
        val bmp = draw(root)
        // The text rows only (the temperature below it ends inside the card), right of the card's border.
        var rightmost = -1
        for (y in (condition.top + leftTop(condition, root)) until (leftTop(condition, root) + condition.top + condition.height)) {
            for (x in shown.width + 1 until bmp.width) if (bmp.getPixel(x, y) ushr 24 != 0) rightmost = maxOf(rightmost, x)
        }
        assertTrue("the glyphs end at the text's own edge, not the card's (drawn to $rightmost, text to $textRight)", rightmost >= textRight - 4)
    }

    private fun leftTop(v: View, root: View): Int {
        var y = 0
        var c: View = v.parent as View
        while (c !== root) { y += c.top; c = c.parent as View }
        return y
    }

    // ------------------------------------------------------------------ "P…" (#1110, #1128)

    private fun cutView(text: String, boxPx: Int): GeckoCutText = GeckoCutText(activity).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        this.text = text
        textSize = 14f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        measure(View.MeasureSpec.makeMeasureSpec(boxPx, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test
    fun theEllipsisIsNotKernedAgainstTheLastKeptLetter() {
        // A glance name at 150 px: "Patio Heater" keeps "P" and the "…" in its 21.5 px box. Roboto kerns "P" and a
        // following dot ("P…" is 3 px under the sum of its parts at 21 px: 24 against 27), Minikin shapes the kept text and
        // Android's ellipsis as one run, and Gecko sets its marker as a run of its own, after the P's own advance. The
        // device run's crop: GeckoView's first dot 4 device px right of Vitro's, box 18.12 CSS px against 16.67.
        val paint = TextView(activity).apply { textSize = 14f }.paint
        val parts = paint.measureText("P") + paint.measureText("…")
        val kerned = paint.measureText("P…")
        assertTrue("Roboto kerns P and the ellipsis (whole $kerned, parts $parts)", parts - kerned >= 1f)
        // A box that keeps the P and not the "a" after it, in Gecko's rule and Android's.
        val box = ceil(parts).toInt() + 1
        val view = cutView("Patio Heater", box)
        assertEquals("P…", view.layout.text.toString().replace("﻿", ""))
        assertNull("the view shows Gecko's cut, not Android's ellipsis", view.ellipsize)
        assertEquals("the glyphs sit where Gecko puts them: the P, then the marker at its own advance", parts, view.layout.getLineWidth(0), 0.6f)
        assertEquals("TalkBack still reads the whole name", "Patio Heater", view.text.toString())
    }

    @Test
    fun anEllipsisAfterALetterThatDoesNotKernKeepsAndroidsOwnLayout() {
        // "n" and the "…" don't kern (26 and 26): nothing to undo, so the view stays a plain Android one-line ellipsis.
        val paint = TextView(activity).apply { textSize = 14f }.paint
        assertEquals(paint.measureText("n") + paint.measureText("…"), paint.measureText("n…"), 0.05f)
        val box = ceil(paint.measureText("Kitchen Pe…")).toInt() + 1
        val view = cutView("Kitchen Pendant", box)
        assertTrue("shows its text cut at \"…\"", view.layout.text.toString().replace("﻿", "").endsWith("…"))
        assertEquals(TextUtils.TruncateAt.END, view.ellipsize)
    }

    // ------------------------------------------------------------------ m-entity-sensor-unknown (#1344)

    @Test
    fun anEntityCardsValueKeepsItsFourPixelMarginWithoutAUnit() {
        // hui-entity-card: `.value.first-part { margin-right: 4px }`, unit or none. "Unknown" (28 px, 115.7 CSS px) in a
        // 150 px card has 116.7 px of `.info`, less the 4 px: 112.7. GeckoView draws "Unkno…"; Vitro drew it whole.
        put("sensor.sensor_unknown", "unknown", "unit_of_measurement" to "°C", "device_class" to "temperature", "friendly_name" to "Living Room Temperature")
        fun valueOf(widthDp: Int): TextView {
            val card = EntityCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.sensor_unknown"}""")))
            val (_, shown) = show(card, widthDp, 120)
            return all(shown).filterIsInstance<TextView>().first { it.text.toString().startsWith("Unk") }
        }
        val whole = valueOf(324).paint.measureText("Unknown")
        fun shows(v: TextView) = v.layout.text.toString().replace("﻿", "")
        fun inner(v: TextView) = (v.parent as ViewGroup).let { it.width - it.paddingLeft - it.paddingRight }
        // The narrowest card that shows the word whole, and the one a step narrower (1.5 px): the narrower one has the
        // word's room (its `.info` inner box is at least the word) but not the 4 px the margin takes, so it is cut.
        val fits = (100..324).first { shows(valueOf(it)) == "Unknown" }
        val cut = valueOf(fits - 1)
        assertTrue("one step narrower, the card still has the word's room ${inner(cut)} px >= $whole", inner(cut) >= whole)
        assertTrue("and cuts it all the same: ${shows(cut)}", shows(cut).startsWith("Unk") && shows(cut).endsWith("…"))
        assertTrue("the whole word needed the margin too (inner ${inner(valueOf(fits))} px, word $whole)", inner(valueOf(fits)) - whole >= 4 * dp - 1f)
        // The margin is the value's, so a unit after it (a number) sits 4 px from it as before.
        val withUnit = EntityCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.sensor_unknown"}""")))
        put("sensor.sensor_unknown", "21.4", "unit_of_measurement" to "°C", "device_class" to "temperature", "friendly_name" to "Living Room Temperature")
        val (_, shown) = show(withUnit, 324, 120)
        val num = all(shown).filterIsInstance<TextView>().first { it.text.toString() == "21.4" }
        val unit = all(shown).filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        assertEquals((4 * dp).roundToInt(), (unit.parent as ViewGroup).let { unit.left - num.right })
    }

    @Test fun aHeadingOnlyFillsTheSidebarColumnOnceItHasAnExactWidth() {
        // The sidebar asks for each column's preferred width before it shares the free space (#3263).
        put("sensor.badge", "Ready", "friendly_name" to "Badge")
        for (withBadge in listOf(false, true)) {
            val config = JSONObject("""{"type":"heading","heading":"Downstairs"}""")
            if (withBadge) config.put("badges", org.json.JSONArray("""[{"type":"entity","entity":"sensor.badge","show_icon":false}]"""))
            val heading = HeadingCardView(ctx(), LovelaceParser.parseCard(config))
            fun measure(width: Int, mode: Int): Int {
                heading.measure(View.MeasureSpec.makeMeasureSpec(width, mode), View.MeasureSpec.UNSPECIFIED)
                heading.layout(0, 0, heading.measuredWidth, heading.measuredHeight)
                return heading.measuredWidth
            }
            val preferred = measure(0, View.MeasureSpec.UNSPECIFIED)
            assertTrue(preferred in 1 until 480)
            assertEquals(preferred, measure(960, View.MeasureSpec.AT_MOST))
            assertEquals(preferred, measure(720, View.MeasureSpec.AT_MOST))
            assertEquals(720, measure(720, View.MeasureSpec.EXACTLY))
            assertEquals(90, measure(90, View.MeasureSpec.AT_MOST))
        }
    }

    // ------------------------------------------------------------------ heading-badges-options (#1173)

    @Test
    fun aHeadingsBadgesFadeOverTheirLastSixteenPixelsWhereTheyOverflow() {
        // `.badges` is `overflow: auto` with `.scroll-fade-end` while its row is wider than it: `mask-image: linear-gradient
        // (to right, transparent 0%, black 0px, black calc(100% - 16px), transparent 100%)` (scroll-fade-controller.ts).
        // At 150 px "On · 5%" is cut by the card's edge: GeckoView fades the "n" out, Vitro drew it whole (weight +39%).
        put("sensor.badge", "A long reading that overflows", "friendly_name" to "Badge")
        val card = HeadingCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "heading", "heading": "Utilities", "heading_style": "subtitle",
                "badges": [{"type": "entity", "entity": "sensor.badge", "show_icon": false}]}""")))
        val (root, shown) = show(card, 150)
        val state = all(shown).filterIsInstance<TextView>().first { it.text.toString().startsWith("A long") }
        val badges = state.parent.parent.parent as ViewGroup
        val at = leftIn(badges, root)
        val bmp = draw(root)
        fun ink(x: Int): Int {
            var best = 0
            for (y in 0 until badges.height) best = maxOf(best, bmp.getPixel(at + x, leftTop(badges, root) + badges.top.coerceAtLeast(0) + y).let { it ushr 24 })
            return best
        }
        val fade = (16 * dp).roundToInt()
        val w = badges.width
        assertTrue("the row overflows its box", (badges.getChildAt(0).measuredWidth) > w + dp)
        val before = (0 until (w - fade)).maxOf(::ink)
        assertTrue("text is drawn before the fade ($before)", before > 200)
        assertTrue("the last column is faded out (${ink(w - 1)} of $before)", ink(w - 1) <= before / 8)
        val half = ink(w - fade / 2)
        assertTrue("and half way it is half way ($half of $before)", half in 1 until before)
        // With room, no fade: the same card at 324 px draws its badge whole.
        val (root2, wide) = show(HeadingCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "heading", "heading": "Utilities", "heading_style": "subtitle",
                "badges": [{"type": "entity", "entity": "sensor.badge", "show_icon": false}]}"""))), 560)
        val state2 = all(wide).filterIsInstance<TextView>().first { it.text.toString().startsWith("A long") }
        val badges2 = state2.parent.parent.parent as ViewGroup
        assertNotNull(root2)
        assertTrue("no overflow, no fade", badges2.getChildAt(0).measuredWidth <= badges2.width + dp)
    }

    // ------------------------------------------------------------------ markdown-cardmod (#1128)

    @Test
    fun aMarkdownRunAtFifteenPixelsIsDrawnAtTwentyTwoAndAHalfDevicePixels() {
        // `h4 { font-size: 15px }` at 1.5x is 22.5 device px. AbsoluteSizeSpan took 23 and drew "Humidity 47%" 154 device px
        // wide where GeckoView's 22.5 px run is 149.85: ink 149 against 145 on the device run, +2.8% past the ±3% gate with
        // the other runs of the card.
        val card = dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "markdown", "text_only": true, "content": "#### Humidity 47%",
                "card_mod": {"style": {"ha-markdown$": "ha-markdown-element h4 { font-size: 15px; font-weight: 400; margin: 0; }"}}}""")))
        val (_, shown) = show(card, 150)
        val tv = all(shown).filterIsInstance<TextView>().first { it.text.toString() == "Humidity 47%" }
        val spanned = tv.text as android.text.Spanned
        val size = spanned.getSpans(0, spanned.length, dev.glassworks.engine.vitro.cards.MdSizeSpan::class.java).single()
        assertEquals(22.5f, size.px, 0f)
        val face = spanned.getSpans(0, spanned.length, dev.glassworks.engine.vitro.cards.MdTypefaceSpan::class.java).single().face
        fun widthAt(px: Float) = android.text.TextPaint().apply { cssTypeface = face; textSize = px }.measureText("Humidity 47%")
        assertEquals("laid out at 22.5 px", widthAt(22.5f), tv.layout.getLineWidth(0), 1.2f)
        assertTrue("and not at 23 px (${widthAt(23f)})", tv.layout.getLineWidth(0) < widthAt(23f) - 1f)
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}

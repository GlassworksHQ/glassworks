/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoMarkerRun
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.Date

/**
 * Cards the device parity run left a case or two short of matching (the Vitro parity issues #1344 and #1405): what HA's
 * CSS does that Vitro's views didn't.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: words wider than a 150 px card's line
@Config(sdk = [34], application = Application::class)
class NearClosedParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(card: CardSurface, widthPx: Int, heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT): CardSurface {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(widthPx, heightPx))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        return card
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /**
     * `.value` is `.first-part { margin-right: 4px }` with or without a unit after it (hui-entity-card.ts): in a 150 px
     * column the state "Unknown" has 4 px less than `.info`'s box and GeckoView cuts it "Unkno…" (device parity case
     * w150/m-entity-sensor-unknown).
     */
    @Test
    fun anEntityCardsValueKeepsItsFourPixelMarginWithNoUnit() {
        store.putLocal(EntityState("sensor.t", "unknown", mapOf("friendly_name" to "Temperature"), 0.0, 0.0))
        val card = show(EntityCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.t"}"""))), 150)
        val value = all(card).filterIsInstance<TextView>().first { it.text.toString() == "Unknown" }
        val lp = value.layoutParams as LinearLayout.LayoutParams
        assertEquals("the value's margin-right", Math.round(4 * activity.resources.displayMetrics.density), lp.marginEnd)
        assertEquals(0, ((value.parent as ViewGroup).let { p -> all(p).filterIsInstance<TextView>().first { it !== value } .layoutParams as LinearLayout.LayoutParams }).marginStart)
    }

    /**
     * `.date-text` is `white-space: pre-line; overflow: hidden; text-overflow: ellipsis`: a word wider than the card
     * isn't broken in two ("Thurs" over "day,", as Android wraps it) but cut with its own "…", and a line cut like that
     * starts at the box's start (device parity cases w150/s-date-date_size-large and -medium). The card is 150 px at
     * density 1 here: a 116 px box, where each of the date's words at 40 px is wider than the box or close to it.
     */
    @Test
    fun aDateCardCutsAWordWiderThanItItsLineAndNeverBreaksIt() {
        val card = show(DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "date", "date_size": "large"}"""))), 150, 120)
        val words = (card as DateCardView).textAt(Date()).split(" ")
        val shown = all(card).filterIsInstance<TextView>().first { v -> v.text.isNotEmpty() && words.first().startsWith(v.text.toString().take(2)) }
        val lines = shown.text.toString().split('\n')
        assertEquals("a line to a word: $lines of $words", words.size, lines.size)
        assertEquals("and Android lays out no more lines than that", words.size, shown.layout.lineCount)
        for (line in lines) {
            val piece = line.removeSuffix("…")
            assertTrue("a line is a whole word or the start of one with its own \"…\", never a piece cut out of a word: '$line' of $words",
                line in words || (line.endsWith("…") && words.any { it.startsWith(piece) }))
        }
        assertTrue("at least one word is wider than the box and cut: $lines", lines.any { it.endsWith("…") })
    }

    /**
     * A box too narrow for even one letter and the "…" (70 px: 36 px at 40 px): Gecko draws no lone "…" but the text
     * clipped at the box. A line is still never a word broken in two: each is the start of its word, one line a word.
     */
    @Test
    fun aDateBoxTooNarrowForALetterAndItsEllipsisClipsEachWordOnItsOwnLine() {
        val card = show(DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "date", "date_size": "large"}"""))), 70, 120)
        val words = (card as DateCardView).textAt(Date()).split(" ")
        val shown = all(card).filterIsInstance<TextView>().first { v -> v.text.isNotEmpty() && words.first().startsWith(v.text.toString().take(1)) }
        val lines = shown.text.toString().split('\n')
        assertEquals("a line to a word: $lines of $words", words.size, lines.size)
        assertEquals(words.size, shown.layout.lineCount)
        for ((line, word) in lines.zip(words)) assertTrue("'$line' starts '$word'", word.startsWith(line))
    }

    /**
     * GeckoView draws a cut line's "…" as a run of its own, so the letter before it isn't kerned against it ("P…" drew its
     * dots early in a glance card). The date's lines carry the same marker run GeckoCutText puts on its "…" (the date
     * lane's wrap and the text-widths lane's cut each had half of this).
     */
    @Test
    fun aDateLinesCutEllipsisIsShapedApartFromItsLastLetter() {
        val card = show(DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "date", "date_size": "large"}"""))), 150, 120)
        val shown = all(card).filterIsInstance<TextView>().first { it.text.contains("…") }
        val text = shown.text as android.text.Spanned
        val cutLines = text.toString().split('\n').count { it.endsWith("…") }
        assertTrue("a cut line: $text", cutLines > 0)
        val runs = text.getSpans(0, text.length, GeckoMarkerRun::class.java)
        assertEquals(cutLines, runs.size)
        for (run in runs) {
            assertEquals("the marker run is the ellipsis alone", "…", text.subSequence(text.getSpanStart(run), text.getSpanEnd(run)).toString())
        }
    }

    /**
     * Gecko breaks Thai, CJK and full-width text between characters with no space (`white-space: pre-line` wraps the
     * date there), so a wrapping, unclamped block leaves such a text to Android's own wrapping, which breaks between them
     * too, and never cuts it into one cut word; a Latin date still gets Gecko's cut.
     */
    @Test
    fun aDateInCjkWrapsBetweenCharactersWhereGeckoDoesAndALatinOneIsCutAtItsWord() {
        fun view(text: String) = GeckoWrapText(activity).apply {
            preLine = true
            centerLines = true
            maxLines = Int.MAX_VALUE
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 60f)
            this.text = text
            measure(View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        }
        val cjk = "2026年12月2日水曜日"
        assertEquals(cjk, view(cjk).text.toString())
        val latin = view("Thursday,")
        assertTrue(latin.text.toString(), latin.text.toString().endsWith("…"))
    }

    /**
     * A ViewGroup with padding also clips its children to the padding box, whatever `clipChildren` says
     * (ViewGroup.dispatchDraw), so a card that spills past its edges as HA's `ha-card` does has to give that up too:
     * the clock's digits and the weather condition were cut at the card's border (device parity cases w150/clock,
     * w150/s-clock-*, w150/weather-current).
     */
    @Test
    fun aCardThatSpillsPastItsEdgesDoesNotClipItsChildrenToItsPadding() {
        val clock = show(ClockCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "clock", "clock_size": "large"}"""))), 225)
        assertTrue(clock.contentSpills)
        assertFalse("the clock keeps its children to the padding box", clock.clipToPadding)
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("friendly_name" to "Home", "temperature" to 12.2, "temperature_unit" to "°C"), 0.0, 0.0))
        val weather = show(WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false}"""))), 225)
        assertTrue(weather.contentSpills)
        assertFalse(weather.clipToPadding)
    }

    @Test
    fun anUnavailableWeatherCardShowsNothingButItsWarning() {
        store.putLocal(EntityState("weather.gone", "unavailable", mapOf("friendly_name" to "Home"), 0.0, 0.0))
        val card = show(WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.gone"}"""))), 225, 372)
        val shown = all(card).filter { it.isShown }.filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(shown.toString(), listOf("Entity is currently unavailable: Home (weather.gone)"), shown)
    }
}

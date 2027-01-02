/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ScrollPath
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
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
import org.junit.Rule

/**
 * [ScrollPath.contentClip] on the Android versions the panels run (the S1's Android 10, Android 8), not only the
 * newest: up to Android 10 `GradientDrawable.getCornerRadii()` clones its array without a null check, so it throws
 * for a drawable rounded with `setCornerRadius()`, which is every card's (an S1 run, 2026-11-28: every card showed
 * its error card). The outline clip reads no radius back from that getter.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class OutlineClipSdkTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun reset() {
        VitroClock.reset()
        ScrollPath.cull = true
        ScrollPath.contentClip = true
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    /** [card] on screen at a column's width, drawn once (where its clip is decided and its draw guarded). */
    private fun show(card: CardSurface, widthPx: Int = 476): CardSurface {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        val bmp = Bitmap.createBitmap(card.width.coerceAtLeast(1), card.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        idle()
        return card
    }

    @Test
    fun aCardRoundedWithSetCornerRadiusDrawsAndDecidesItsClip() {
        ScrollPath.contentClip = true
        // The theme's card: a GradientDrawable rounded with setCornerRadius (CardSurface.applyTheme).
        val inside = object : CardSurface(ctx()) {}
        assertTrue((inside.background as GradientDrawable).let { it.cornerRadius > 0f })
        inside.addView(View(activity).apply { setBackgroundColor(0xFF00FF00.toInt()) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40).apply { setMargins(16, 16, 16, 16) })
        show(inside)
        assertNull("drew without failing", inside.failure)
        assertNull(OutlineClip.needsClip(inside))
        assertFalse(inside.clipToOutline)

        val corner = object : CardSurface(ctx()) {}
        corner.addView(View(activity).apply { setBackgroundColor(0xFF00FF00.toInt()) }, FrameLayout.LayoutParams(476, 40))
        show(corner)
        assertNull(corner.failure)
        assertNotNull(OutlineClip.needsClip(corner))
        assertTrue(corner.clipToOutline)
    }

    @Test
    fun aChildCanMoveIntoACornerWithoutAnotherLayout() {
        ScrollPath.contentClip = true
        val card = object : CardSurface(ctx()) {}
        val child = View(activity).apply { setBackgroundColor(0xFF00FF00.toInt()) }
        card.addView(child, FrameLayout.LayoutParams(100, 40).apply { setMargins(16, 16, 16, 16) })
        show(card)
        assertFalse(card.clipToOutline)

        child.translationX = -16f
        child.translationY = -16f
        assertNotNull(OutlineClip.needsClip(card))
        card.draw(Canvas(Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)))
        assertTrue(card.clipToOutline)
    }

    @Test
    fun heavysCardsDrawWithTheKnobOn() {
        ScrollPath.contentClip = true
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180), 0.0, 0.0))
        store.putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan"), 0.0, 0.0))
        val tile = show(TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen"}"""))))
        val entities = show(EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["light.kitchen", "switch.fan"]}"""))))
        for (card in listOf(tile, entities)) {
            assertNull("${card.javaClass.simpleName} drew without failing", card.failure)
            assertFalse(card.clipToOutline)
        }
    }

    @Test
    fun aRippleRoundedLikeTheCardKeepsNoClipAndAGradientWithFourRadiiKeepsIt() {
        ScrollPath.contentClip = true
        val card = object : CardSurface(ctx()) {}
        // A child filling the card, its background rounded per corner (setCornerRadii): unknown radius, clip kept.
        card.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadii = FloatArray(8) { 4f }; setColor(0xFF223344.toInt()) }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 60))
        show(card)
        assertNull(card.failure)
        assertTrue(card.clipToOutline)
        assertEquals(true, OutlineClip.needsClip(card)?.isNotEmpty())
    }

    /** Where [card]'s texts matching [which] draw, in the card's own coordinates. */
    private fun textBounds(card: CardSurface, which: (String) -> Boolean): Rect {
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val out = Rect()
        for (tv in all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && which(it.text.toString()) }) {
            val r = Rect(0, 0, tv.width, tv.height)
            card.offsetDescendantRectToMyCoords(tv, r)
            out.union(r)
        }
        return out
    }

    /** Pixels [card] draws past its end, drawn in a parent wider than it that doesn't clip it (as the grids don't). */
    private fun inkPastEnd(card: CardSurface): Int {
        val side = 120
        val root = FrameLayout(activity).apply { clipChildren = false }
        (card.parent as? ViewGroup)?.removeView(card)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(card.width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = side })
        idle()
        // Attaching a clock renders the wall clock's time again: put its digits back to the instant the test drew them at.
        if (card is ClockCardView) {
            VitroClock.freeze(CLOCK_AT_MS)
            card.renderAt(java.util.Date(CLOCK_AT_MS))
        }
        idle()
        val bmp = Bitmap.createBitmap(card.width + 2 * side, card.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        var n = 0
        for (y in 0 until bmp.height) for (x in side + card.width + 2 until bmp.width) if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 0) n++
        return n
    }

    /**
     * HA's `ha-card` has no `overflow: hidden`, and neither the clock card nor the weather card adds one: a large clock
     * in HA's narrowest column (150 CSS px, 225 px here) centers its digits and shows them past both edges, and a
     * `very-very-narrow` weather card's "Partly cloudy" runs past its end. Vitro cut both at the card: its outline clip,
     * its child clip and its hardware layer (device parity cases w150/clock, w150/s-clock-clock_size-large,
     * w150/weather-current). A tile keeps deciding its clip from its content.
     */
    @Test
    fun aClockAndAWeatherCardShowWhatSpillsPastThemAsHaDoes() {
        ScrollPath.contentClip = true
        val clock = ClockCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "clock", "clock_size": "large", "time_format": "24"}""")))
        show(clock, 225)
        // At one instant, not the wall clock's: how much ink the last digit puts past the card's end depends on the digit
        // (a "1" has none: the box spills, the glyph doesn't reach), so the check below failed at some minutes of the day.
        VitroClock.freeze(CLOCK_AT_MS)
        clock.renderAt(java.util.Date(CLOCK_AT_MS))
        idle()
        assertNull("drew without failing", clock.failure)
        val digits = textBounds(clock) { t -> t.isNotEmpty() && t.all { it.isDigit() || it == ':' } }
        assertTrue("the digits spill past both edges: $digits in ${clock.width}", digits.left < 0 && digits.right > clock.width)
        assertTrue(clock.contentSpills)
        assertFalse("no outline clip", clock.clipToOutline)
        assertFalse("no child clip", clock.clipChildren)
        assertTrue("no hardware layer", LayerPool.spillsPastCard(clock))
        // And drawn there: no padded view on the way cuts them (clipToPadding, the card's border inset among them).
        assertTrue("the digits are drawn past the card's end", inkPastEnd(clock) > 100)

        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("friendly_name" to "Home", "temperature" to 12.2, "temperature_unit" to "°C"), 0.0, 0.0))
        val weather = WeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false}""")))
        show(weather, 225)
        assertNull(weather.failure)
        val state = textBounds(weather) { it == "Partly cloudy" }
        assertTrue("the condition runs past the end: $state in ${weather.width}", state.right > weather.width)
        assertTrue(weather.contentSpills)
        assertFalse(weather.clipToOutline)
        assertFalse(weather.clipChildren)
        assertTrue(LayerPool.spillsPastCard(weather))

        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen"), 0.0, 0.0))
        val tile = show(TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen"}"""))))
        assertFalse(tile.contentSpills)
        assertFalse(LayerPool.spillsPastCard(tile))
    }

    /**
     * A history graph's title whose one word is wider than a 150 CSS px card ("Temperatures" at 24 px) runs past the
     * card's end in HA (`ha-card` and the card's `.card-header` don't clip), over the gap and the next column. Vitro cut
     * it at the header's padding and then at the card (device parity w150/history-graph-legend-more, statistics-graph).
     */
    @Test
    fun aHistoryGraphTitleWiderThanTheCardShowsPastItsEnd() {
        ScrollPath.contentClip = true
        val card = dev.glassworks.engine.vitro.cards.HistoryGraphCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "history-graph", "title": "Temperatures", "entities": ["sensor.attic"]}""")))
        show(card, 225)
        assertNull(card.failure)
        val title = textBounds(card) { it == "Temperatures" }
        assertTrue("the title runs past the end: $title in ${card.width}", title.right > card.width)
        assertTrue(card.contentSpills)
        assertFalse("no outline clip", card.clipToOutline)
        assertFalse("no child clip", card.clipChildren)
        assertFalse("no clip at the border's inset", card.clipToPadding)
        assertTrue(LayerPool.spillsPastCard(card))
        fun up(v: View): List<ViewGroup> = generateSequence(v.parent as? ViewGroup) { it.parent as? ViewGroup }.takeWhile { it !== card }.toList()
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val tv = all(card).filterIsInstance<TextView>().first { it.text.toString() == "Temperatures" }
        for (p in up(tv)) {
            assertFalse("${p.javaClass.simpleName} clips its children", p.clipChildren)
            assertFalse("${p.javaClass.simpleName} clips at its padding", p.clipToPadding)
        }

        // A title that fits keeps the card's usual clip and layer.
        val fits = dev.glassworks.engine.vitro.cards.HistoryGraphCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "history-graph", "title": "Attic", "entities": ["sensor.attic"]}""")))
        show(fits, 476)
        assertFalse(fits.contentSpills)
    }

    private companion object {
        /**
         * 2023-11-14 22:08:00 UTC: the clock's minutes end in an 8, a digit whose glyph reaches the end of its box, in any
         * time zone (a half hour or 45 minutes' offset makes it 38 or 53, still no 1).
         */
        const val CLOCK_AT_MS = 1_699_999_680_000L
    }
}
